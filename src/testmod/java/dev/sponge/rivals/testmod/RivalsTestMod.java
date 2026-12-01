package dev.sponge.rivals.testmod;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.sponge.rivals.gui.ProgressMenu;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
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

/** /rtest join|leave <name>: mock players with a real PlayerList entry, for testing without a client. */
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
				.then(Commands.literal("menu").then(Commands.argument("name", StringArgumentType.word())
					.then(Commands.argument("click", IntegerArgumentType.integer(-1, 53)).executes(ctx -> {
						try {
						ServerPlayer player = ctx.getSource().getServer().getPlayerList().getPlayerByName(StringArgumentType.getString(ctx, "name"));
						int click = IntegerArgumentType.getInteger(ctx, "click");
						if (click < 0 || !(player.containerMenu instanceof ProgressMenu)) {
							ProgressMenu.open(player, dev.sponge.rivals.AdvancementRivals.race());
						} else {
							player.containerMenu.clicked(click, 0, ContainerInput.PICKUP, player);
						}
						StringBuilder out = new StringBuilder();
						for (int i = 0; i < 54; i++) {
							ItemStack stack = player.containerMenu.getSlot(i).getItem();
							if (stack.isEmpty() || stack.getItem().toString().contains("glass_pane")) {
								continue;
							}
							out.append(i).append(' ').append(stack.getItem()).append(" \"").append(stack.getHoverName().getString()).append('"');
							ItemLore lore = stack.get(DataComponents.LORE);
							if (lore != null) {
								out.append(" | ").append(String.join(" / ", lore.lines().stream().map(Component::getString).toList()));
							}
							out.append('\n');
						}
						ctx.getSource().sendSuccess(() -> Component.literal(out.toString()), false);
						return 1;
					} catch (Throwable t) {
						t.printStackTrace();
						throw t;
					}
					}))))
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
