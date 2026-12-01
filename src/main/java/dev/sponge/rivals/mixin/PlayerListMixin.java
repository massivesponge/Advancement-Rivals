package dev.sponge.rivals.mixin;

import dev.sponge.rivals.AdvancementRivals;
import dev.sponge.rivals.race.RaceManager;
import java.net.SocketAddress;
import net.minecraft.network.chat.Component;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Refuses logins while the server is locked between play sessions (/rivals lock). */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
	@Inject(method = "canPlayerLogin", at = @At("HEAD"), cancellable = true)
	private void rivals$refuseWhileLocked(SocketAddress address, NameAndId nameAndId, CallbackInfoReturnable<Component> cir) {
		RaceManager race = AdvancementRivals.race();
		if (race == null) {
			return;
		}
		Component refusal = race.checkLogin(nameAndId);
		if (refusal != null) {
			cir.setReturnValue(refusal);
		}
	}
}
