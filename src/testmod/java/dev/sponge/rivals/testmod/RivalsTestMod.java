package dev.sponge.rivals.testmod;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.Commands;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;

/** /rtest join|leave <name>, /rtest fill: mock players with a real PlayerList entry, for testing without a client. */
public class RivalsTestMod implements ModInitializer {
	@Override
	public void onInitialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, registries, env) -> dispatcher.register(
			Commands.literal("rtest")
				.then(Commands.literal("join").then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
					String name = StringArgumentType.getString(ctx, "name");
					join(ctx.getSource().getServer(), name);
					ctx.getSource().sendSuccess(() -> Component.literal("joined " + name), false);
					return 1;
				})))
				.then(Commands.literal("fill").executes(ctx -> {
					MinecraftServer server = ctx.getSource().getServer();
					var race = dev.sponge.rivals.AdvancementRivals.race();
					if (race == null) {
						return 0;
					}
					int joined = 0;
					for (var team : race.config().teams) {
						for (String name : team.players) {
							if (server.getPlayerList().getPlayerByName(name) == null) {
								join(server, name);
								joined++;
							}
						}
					}
					int count = joined;
					ctx.getSource().sendSuccess(() -> Component.literal("joined " + count + " fake players"), false);
					return count;
				}))
				.then(Commands.literal("leave").then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
					String name = StringArgumentType.getString(ctx, "name");
					ServerPlayer player = ctx.getSource().getServer().getPlayerList().getPlayerByName(name);
					if (player == null) {
						return 0;
					}
					player.connection.disconnect(Component.literal("bye"));
					ctx.getSource().sendSuccess(() -> Component.literal("left " + name), false);
					return 1;
				})))
		));
	}

	private static void join(MinecraftServer server, String name) {
		UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(uuid, name), false);
		ServerPlayer player = new ServerPlayer(server, server.overworld(), cookie.gameProfile(), cookie.clientInformation());
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		server.getPlayerList().placeNewPlayer(connection, player, cookie);
	}
}
