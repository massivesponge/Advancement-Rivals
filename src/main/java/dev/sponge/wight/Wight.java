package dev.sponge.wight;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.sponge.wight.config.WightConfig;
import dev.sponge.wight.gui.ProgressMenu;
import dev.sponge.wight.race.RaceManager;
import dev.sponge.wight.web.WebServer;
import java.io.IOException;
import java.nio.file.Path;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Wight implements ModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("wight");
	private static final int MENU_REFRESH_TICKS = 20;

	private static @Nullable RaceManager race;
	private static long ticks;

	public static @Nullable RaceManager race() {
		return race;
	}

	@Override
	public void onInitialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(Wight::onServerStarted);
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
		ServerTickEvents.END_SERVER_TICK.register(Wight::onTick);
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommands(dispatcher));
	}

	private static void onServerStarted(MinecraftServer server) {
		Path configFile = FabricLoader.getInstance().getConfigDir().resolve("wight.json");
		try {
			WightConfig config = WightConfig.load(configFile);
			race = new RaceManager(server, configFile, config);
			Path cacheDir = FabricLoader.getInstance().getGameDir().resolve("wight-cache");
			WebServer.start(config.web, cacheDir, SharedConstants.getCurrentVersion().id(), race);
		} catch (IOException | RuntimeException e) {
			LOGGER.error("Wight is disabled: could not load {}", configFile, e);
			race = null;
		}
	}

	private static void onServerStopping() {
		WebServer.stop();
		if (race != null) {
			race.save();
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
		if (ticks % MENU_REFRESH_TICKS == 0) {
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				if (player.containerMenu instanceof ProgressMenu menu) {
					menu.refreshIfChanged();
				}
			}
		}
	}

	private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
		// Op only: the GUI shows every team's progress, and teammates already share advancements.
		dispatcher.register(Commands.literal("progress")
			.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
			.executes(Wight::openMenu));

		dispatcher.register(Commands.literal("wight")
			.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
			.executes(Wight::openMenu)
			.then(Commands.literal("start")
				.executes(ctx -> withRace(ctx, r -> {
					r.start();
					return "Race started";
				})))
			.then(Commands.literal("reset")
				.then(Commands.literal("confirm")
					.executes(ctx -> withRace(ctx, r -> {
						r.reset();
						return "All team progress cleared and shared advancements revoked";
					}))))
			.then(Commands.literal("lock")
				.executes(ctx -> withRace(ctx, r -> lockMessage(r.lock(null))))
				.then(Commands.argument("message", StringArgumentType.greedyString())
					.executes(ctx -> withRace(ctx, r -> lockMessage(r.lock(StringArgumentType.getString(ctx, "message")))))))
			.then(Commands.literal("unlock")
				.executes(ctx -> withRace(ctx, r -> {
					r.unlock();
					return "Server unlocked, players can join again";
				})))
			.then(Commands.literal("reload")
				.executes(ctx -> withRace(ctx, r -> {
					r.reloadConfig();
					return "Config reloaded (restart the server to apply web settings)";
				}))));
	}

	private static String lockMessage(int kicked) {
		return "Server locked, only ops can join (kicked " + kicked + " player" + (kicked == 1 ? "" : "s") + ")";
	}

	private static int openMenu(CommandContext<CommandSourceStack> ctx) {
		ServerPlayer player = ctx.getSource().getPlayer();
		if (player == null || race == null) {
			ctx.getSource().sendFailure(Component.literal(race == null ? "Wight is not running, check the server log" : "Only players can open the progress view"));
			return 0;
		}
		ProgressMenu.open(player, race);
		return 1;
	}

	private interface RaceAction {
		String run(RaceManager race) throws Exception;
	}

	private static int withRace(CommandContext<CommandSourceStack> ctx, RaceAction action) {
		if (race == null) {
			ctx.getSource().sendFailure(Component.literal("Wight is not running, check the server log"));
			return 0;
		}
		try {
			String message = action.run(race);
			ctx.getSource().sendSuccess(() -> Component.literal(message), true);
			return 1;
		} catch (Exception e) {
			ctx.getSource().sendFailure(Component.literal("Failed: " + e.getMessage()));
			return 0;
		}
	}
}
