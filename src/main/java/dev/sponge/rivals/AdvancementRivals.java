package dev.sponge.rivals;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import dev.sponge.rivals.config.RivalsConfig;
import dev.sponge.rivals.config.RivalsConfig.TeamConfig;
import dev.sponge.rivals.race.RaceManager;
import dev.sponge.rivals.race.Viewer;
import dev.sponge.rivals.web.WebServer;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AdvancementRivals implements ModInitializer {
	public static final String MOD_ID = "advancement_rivals";
	public static final String COMMAND = "rivals";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
	private static final Predicate<CommandSourceStack> OPS = Commands.hasPermission(Commands.LEVEL_GAMEMASTERS);
	private static final String NOT_RUNNING = "Advancement Rivals is not running, check the server log";

	private static @Nullable RaceManager race;
	private static long ticks;

	public static @Nullable RaceManager race() {
		return race;
	}

	@Override
	public void onInitialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(AdvancementRivals::onServerStarted);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> onServerStopping());
		ServerLifecycleEvents.AFTER_SAVE.register((server, flush, force) -> {
			if (race != null) {
				race.save();
			}
		});
		ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resources, success) -> {
			if (race != null && success) {
				race.rebuildCatalog();
			}
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (race != null) {
				race.onJoin(handler.player);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (race != null) {
				race.markChanged();
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(AdvancementRivals::onTick);
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommands(dispatcher));
	}

	private static void onServerStarted(MinecraftServer server) {
		Path configDir = FabricLoader.getInstance().getConfigDir();
		Path configFile = configDir.resolve(MOD_ID + ".json");
		try {
			migrateLegacyConfig(configDir.resolve("wight.json"), configFile);
			RivalsConfig config = RivalsConfig.load(configFile);
			race = new RaceManager(server, configFile, config);
			Path cacheDir = FabricLoader.getInstance().getGameDir().resolve(MOD_ID + "-cache");
			WebServer.start(config.web, cacheDir, SharedConstants.getCurrentVersion().id(), race);
		} catch (IOException | RuntimeException e) {
			LOGGER.error("Advancement Rivals is disabled: could not load {}", configFile, e);
			race = null;
		}
	}

	/** Servers set up before the rename keep their config. The world state is picked up by RaceManager. */
	private static void migrateLegacyConfig(Path legacy, Path configFile) throws IOException {
		if (Files.exists(legacy) && !Files.exists(configFile)) {
			Files.copy(legacy, configFile);
			LOGGER.info("Copied {} to {}", legacy, configFile);
		}
	}

	private static void onServerStopping() {
		WebServer.stop();
		if (race != null) {
			race.onServerStopping();
			race = null;
		}
	}

	private static void onTick(MinecraftServer server) {
		if (race == null) {
			return;
		}
		ticks++;
		race.tick(ticks);
		WebServer.tick(race, ticks);
	}

	// ---- commands ----

	private static final SuggestionProvider<CommandSourceStack> TEAM_IDS = (ctx, builder) ->
		SharedSuggestionProvider.suggest(race == null ? List.of() : race.config().teams.stream().map(t -> t.id).toList(), builder);

	private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal(COMMAND)
			.executes(AdvancementRivals::showStandings)
			.then(Commands.literal("teams").executes(AdvancementRivals::listTeams))
			.then(Commands.literal("join")
				.then(Commands.argument("team", StringArgumentType.word()).suggests(TEAM_IDS)
					.executes(ctx -> withRace(ctx, r -> {
						ServerPlayer player = ctx.getSource().getPlayerOrException();
						TeamConfig team = requireTeam(r, StringArgumentType.getString(ctx, "team"));
						requireSelfService(ctx, r);
						r.joinTeam(player.getName().getString(), team);
						return "You joined " + team.name + ". Use /" + COMMAND + " password for the web UI login";
					}))))
			.then(Commands.literal("leave")
				.executes(ctx -> withRace(ctx, r -> {
					ServerPlayer player = ctx.getSource().getPlayerOrException();
					requireSelfService(ctx, r);
					return "You left " + r.leaveTeam(player.getName().getString()).name;
				})))
			.then(Commands.literal("password").executes(AdvancementRivals::showPassword))
			.then(Commands.literal("team").requires(OPS)
				.then(Commands.literal("add")
					.then(Commands.argument("team", StringArgumentType.word()).suggests(TEAM_IDS)
						.then(Commands.argument("player", StringArgumentType.word())
							.suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getOnlinePlayerNames(), builder))
							.executes(ctx -> withRace(ctx, r -> {
								TeamConfig team = requireTeam(r, StringArgumentType.getString(ctx, "team"));
								String player = StringArgumentType.getString(ctx, "player");
								r.joinTeam(player, team);
								return player + " is now on " + team.name;
							})))))
				.then(Commands.literal("remove")
					.then(Commands.argument("player", StringArgumentType.word())
						.suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
							race == null ? List.of() : race.config().teams.stream().flatMap(t -> t.players.stream()).toList(), builder))
						.executes(ctx -> withRace(ctx, r -> {
							String player = StringArgumentType.getString(ctx, "player");
							return player + " was removed from " + r.leaveTeam(player).name;
						})))))
			.then(Commands.literal("start").requires(OPS)
				.executes(ctx -> withRace(ctx, r -> {
					r.start();
					return "Race started";
				})))
			.then(Commands.literal("reset").requires(OPS)
				.then(Commands.literal("confirm")
					.executes(ctx -> withRace(ctx, r -> {
						r.reset();
						return "All team progress cleared and shared advancements revoked";
					}))))
			.then(Commands.literal("lock").requires(OPS)
				.executes(ctx -> withRace(ctx, r -> lockMessage(r.lock(null))))
				.then(Commands.argument("message", StringArgumentType.greedyString())
					.executes(ctx -> withRace(ctx, r -> lockMessage(r.lock(StringArgumentType.getString(ctx, "message")))))))
			.then(Commands.literal("unlock").requires(OPS)
				.executes(ctx -> withRace(ctx, r -> {
					r.unlock();
					return "Server unlocked, players can join again";
				})))
			.then(Commands.literal("reload").requires(OPS)
				.executes(ctx -> withRace(ctx, r -> {
					r.reloadConfig();
					return "Config reloaded (web.enabled, web.mode, web.port and web.downloadTextures need a restart)";
				}))));
	}

	private static TeamConfig requireTeam(RaceManager race, String id) throws IOException {
		TeamConfig team = race.team(id);
		if (team == null) {
			throw new IOException("No team with id " + id + ", see /" + COMMAND + " teams");
		}
		return team;
	}

	/** Ops may always change teams, everyone else only when the config allows it. */
	private static void requireSelfService(CommandContext<CommandSourceStack> ctx, RaceManager race) throws IOException {
		String refusal = race.selfServiceRefusal();
		if (refusal != null && !OPS.test(ctx.getSource())) {
			throw new IOException(refusal);
		}
	}

	private static String lockMessage(int kicked) {
		return "Server locked, only ops can join (kicked " + kicked + " player" + (kicked == 1 ? "" : "s") + ")";
	}

	/** Standings in chat: each team's count as far as privacy allows, the race time and the web link. */
	private static int showStandings(CommandContext<CommandSourceStack> ctx) {
		if (race == null) {
			ctx.getSource().sendFailure(Component.literal(NOT_RUNNING));
			return 0;
		}
		Viewer viewer = viewerOf(ctx.getSource());
		int total = race.catalog().total();
		MutableComponent out = Component.literal(race.config().web.title).withStyle(ChatFormatting.GOLD);
		Long elapsed = race.elapsed();
		String time = elapsed == null ? "not started" : RaceManager.formatDuration(elapsed) + (race.state().isPaused() ? " (paused)" : "");
		out.append(Component.literal("  " + time).withStyle(ChatFormatting.GRAY));
		for (TeamConfig team : race.config().teams) {
			out.append(Component.literal("\n" + team.name + ": ").withStyle(s -> s.withColor(team.rgb())));
			if (!race.visibility(viewer, team).showsCount()) {
				out.append(Component.literal("?/" + total).withStyle(ChatFormatting.DARK_GRAY));
				continue;
			}
			int done = race.doneCount(team.id);
			int percent = total == 0 ? 0 : done * 100 / total;
			out.append(Component.literal(done + "/" + total + " (" + percent + "%)").withStyle(ChatFormatting.WHITE));
			Long finishedIn = race.state().finishTime(race.progress(team.id));
			if (race.progress(team.id).finishedAt != null) {
				out.append(Component.literal(finishedIn == null ? " finished" : " finished in " + RaceManager.formatDuration(finishedIn)).withStyle(ChatFormatting.GOLD));
			}
		}
		Component link = webLink(race);
		if (link != null) {
			out.append(Component.literal("\nLive progress: ").withStyle(ChatFormatting.GRAY)).append(link);
		}
		ctx.getSource().sendSystemMessage(out);
		return 1;
	}

	/** Console and command blocks see everything, like an organizer. */
	private static Viewer viewerOf(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		return player == null ? Viewer.ORGANIZER : race.viewerOf(player);
	}

	/** Clickable web UI address if web.url is set, otherwise a hint with the port. Null if the web UI is off. */
	private static @Nullable Component webLink(RaceManager race) {
		RivalsConfig.WebConfig web = race.config().web;
		if (!web.enabled) {
			return null;
		}
		if (!web.url.isBlank()) {
			return Component.literal(web.url).withStyle(s -> s
				.withColor(ChatFormatting.AQUA)
				.withUnderlined(true)
				.withClickEvent(new ClickEvent.OpenUrl(URI.create(web.url.trim())))
				.withHoverEvent(new HoverEvent.ShowText(Component.literal("Open in browser"))));
		}
		int port = web.isShared() ? race.server().getPort() : web.port;
		return Component.literal("http://<server address>:" + port + "/").withStyle(ChatFormatting.AQUA);
	}

	private static int listTeams(CommandContext<CommandSourceStack> ctx) {
		if (race == null) {
			ctx.getSource().sendFailure(Component.literal(NOT_RUNNING));
			return 0;
		}
		RivalsConfig config = race.config();
		ServerPlayer self = ctx.getSource().getPlayer();
		Viewer viewer = viewerOf(ctx.getSource());
		MutableComponent out = Component.literal("Teams").withStyle(ChatFormatting.GOLD);
		for (TeamConfig team : config.teams) {
			String size = config.maxTeamSize > 0 ? team.players.size() + "/" + config.maxTeamSize : String.valueOf(team.players.size());
			out.append(Component.literal("\n" + team.name).withStyle(s -> s.withColor(team.rgb())))
				.append(Component.literal(" (" + team.id + ", " + size + ")").withStyle(ChatFormatting.GRAY));
			if (race.visibility(viewer, team).showsCount()) {
				out.append(Component.literal(" " + race.doneCount(team.id) + "/" + race.catalog().total()).withStyle(ChatFormatting.YELLOW));
			}
			out.append(Component.literal(": " + (team.players.isEmpty() ? "-" : String.join(", ", team.players))).withStyle(ChatFormatting.WHITE));
		}
		if (self != null && race.selfServiceRefusal() == null && race.teamOf(self).isEmpty()) {
			out.append(Component.literal("\nJoin a team with /" + COMMAND + " join <team>").withStyle(ChatFormatting.GRAY));
		}
		ctx.getSource().sendSystemMessage(out);
		return config.teams.size();
	}

	private static int showPassword(CommandContext<CommandSourceStack> ctx) {
		ServerPlayer player = ctx.getSource().getPlayer();
		if (race == null || player == null) {
			ctx.getSource().sendFailure(Component.literal(race == null ? NOT_RUNNING : "Only players can use this"));
			return 0;
		}
		TeamConfig team = race.teamOf(player).orElse(null);
		if (team == null) {
			ctx.getSource().sendFailure(Component.literal("You are not on a team"));
			return 0;
		}
		Component password = Component.literal(team.password).withStyle(s -> s
			.withColor(ChatFormatting.AQUA)
			.withUnderlined(true)
			.withClickEvent(new ClickEvent.CopyToClipboard(team.password))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal("Click to copy"))));
		ctx.getSource().sendSystemMessage(Component.literal("Web UI password for ")
			.append(Component.literal(team.name).withStyle(s -> s.withColor(team.rgb())))
			.append(": ").append(password));
		Component link = webLink(race);
		if (link != null) {
			ctx.getSource().sendSystemMessage(Component.literal("Log in at ").withStyle(ChatFormatting.GRAY).append(link)
				.append(Component.literal(". Only share the password with your team.").withStyle(ChatFormatting.GRAY)));
		}
		return 1;
	}

	private interface RaceAction {
		String run(RaceManager race) throws Exception;
	}

	private static int withRace(CommandContext<CommandSourceStack> ctx, RaceAction action) {
		if (race == null) {
			ctx.getSource().sendFailure(Component.literal(NOT_RUNNING));
			return 0;
		}
		try {
			String message = action.run(race);
			ctx.getSource().sendSuccess(() -> Component.literal(message), true);
			return 1;
		} catch (Exception e) {
			ctx.getSource().sendFailure(Component.literal(e.getMessage() == null ? e.toString() : e.getMessage()));
			return 0;
		}
	}
}
