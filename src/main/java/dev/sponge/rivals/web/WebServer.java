package dev.sponge.rivals.web;

import dev.sponge.rivals.AdvancementRivals;
import dev.sponge.rivals.config.RivalsConfig;
import dev.sponge.rivals.config.RivalsConfig.TeamConfig;
import dev.sponge.rivals.config.RivalsConfig.Visibility;
import dev.sponge.rivals.config.RivalsConfig.WebConfig;
import dev.sponge.rivals.race.RaceManager;
import dev.sponge.rivals.race.Viewer;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpServerKeepAliveHandler;
import io.netty.handler.timeout.IdleStateHandler;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/** Serves the web UI, either through the Minecraft port (see HttpSniffer) or on its own port. */
public final class WebServer {
	private static final int REBUILD_INTERVAL_TICKS = 10;

	private static volatile Snapshot snapshot = Snapshot.EMPTY;
	private static volatile @Nullable TextureSource textures;
	private static volatile @Nullable RaceManager race;

	private static @Nullable EventLoopGroup group;
	private static @Nullable Channel dedicatedChannel;
	private static long builtVersion = -1;

	private WebServer() {
	}

	public static void start(WebConfig config, Path cacheDir, String minecraftVersion, RaceManager race) {
		if (!config.enabled) {
			return;
		}
		WebServer.race = race;
		if (config.downloadTextures) {
			TextureSource source = new TextureSource(cacheDir, minecraftVersion);
			textures = source;
			Thread loader = new Thread(() -> {
				try {
					source.load();
					race.server().execute(race::markChanged);
				} catch (Exception e) {
					AdvancementRivals.LOGGER.warn("Web UI icons unavailable: {}", e.toString());
				}
			}, "advancement-rivals-textures");
			loader.setDaemon(true);
			loader.start();
		}

		if (config.isShared()) {
			HttpSniffer.setEnabled(true);
			AdvancementRivals.LOGGER.info("Web UI available on the Minecraft server port (http://<server>:<port>/)");
			return;
		}
		group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
		try {
			dedicatedChannel = new ServerBootstrap()
				.group(group)
				.channel(NioServerSocketChannel.class)
				.childHandler(new ChannelInitializer<Channel>() {
					@Override
					protected void initChannel(Channel channel) {
						addHttpHandlers(channel.pipeline());
					}
				})
				.bind(config.port)
				.syncUninterruptibly()
				.channel();
			AdvancementRivals.LOGGER.info("Web UI available on port {}", config.port);
		} catch (Exception e) {
			AdvancementRivals.LOGGER.error("Could not start web UI on port {}", config.port, e);
			stop();
		}
	}

	public static void stop() {
		HttpSniffer.setEnabled(false);
		if (dedicatedChannel != null) {
			dedicatedChannel.close().syncUninterruptibly();
			dedicatedChannel = null;
		}
		if (group != null) {
			group.shutdownGracefully(0, 1, TimeUnit.SECONDS);
			group = null;
		}
		textures = null;
		race = null;
		snapshot = Snapshot.EMPTY;
		builtVersion = -1;
	}

	static void addHttpHandlers(ChannelPipeline pipeline) {
		pipeline.addLast("rivals_idle", new IdleStateHandler(0, 0, 60));
		pipeline.addLast("rivals_http", new HttpServerCodec());
		pipeline.addLast("rivals_keepalive", new HttpServerKeepAliveHandler());
		pipeline.addLast("rivals_aggregator", new HttpObjectAggregator(64 * 1024));
		pipeline.addLast("rivals_handler", new WebHandler());
	}

	/** Rebuilds the JSON snapshot on the server thread when the race changed. */
	public static void tick(RaceManager race, long tick) {
		if (tick % REBUILD_INTERVAL_TICKS != 0 || race.version() == builtVersion) {
			return;
		}
		rebuild(race);
	}

	private static void rebuild(RaceManager race) {
		builtVersion = race.version();
		RivalsConfig config = race.config();
		Map<String, ViewerState> views = new HashMap<>();
		for (TeamConfig team : config.teams) {
			add(views, race, Viewer.team(team.id), team.password);
		}
		if (config.privacy.spectators != Visibility.HIDDEN) {
			add(views, race, Viewer.SPECTATOR, null);
		}
		if (config.web.hasOrganizerLogin()) {
			add(views, race, Viewer.ORGANIZER, config.web.organizerPassword.trim());
		}
		snapshot = new Snapshot(builtVersion, Map.copyOf(views), StateJson.login(race));
	}

	private static void add(Map<String, ViewerState> views, RaceManager race, Viewer viewer, @Nullable String password) {
		views.put(viewer.key(), new ViewerState(password, StateJson.build(race, textures, viewer)));
	}

	/** Immutable view of the race for the web threads, one JSON per possible viewer. */
	record Snapshot(long version, Map<String, ViewerState> viewers, String loginJson) {
		static final Snapshot EMPTY = new Snapshot(-1, Map.of(), "{\"teams\":[]}");

		/** The viewer's JSON if the login is valid, otherwise null. */
		@Nullable String stateFor(@Nullable String viewerKey, @Nullable String password) {
			ViewerState view = viewerKey == null ? null : viewers.get(viewerKey);
			if (view == null) {
				return null;
			}
			if (view.password == null) {
				return view.json;
			}
			return password != null && view.password.equalsIgnoreCase(password.trim()) ? view.json : null;
		}
	}

	/** JSON for one viewer, and the password needed to see it (null for none). */
	record ViewerState(@Nullable String password, String json) {
	}

	static Snapshot snapshot() {
		return snapshot;
	}

	/**
	 * The server stops ticking when nobody is online, so a request may find the snapshot stale.
	 * Rebuild it on the server thread, which still runs tasks while paused. Never blocks.
	 */
	static CompletableFuture<Void> ensureFresh() {
		RaceManager current = race;
		if (current == null || current.version() == snapshot.version()) {
			return CompletableFuture.completedFuture(null);
		}
		return CompletableFuture.runAsync(() -> {
			if (current.version() != builtVersion) {
				rebuild(current);
			}
		}, current.server()).orTimeout(2, TimeUnit.SECONDS).exceptionally(e -> null);
	}

	static @Nullable TextureSource textures() {
		return textures;
	}
}
