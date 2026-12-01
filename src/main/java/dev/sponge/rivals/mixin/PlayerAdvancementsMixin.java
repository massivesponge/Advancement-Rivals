package dev.sponge.rivals.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import dev.sponge.rivals.AdvancementRivals;
import dev.sponge.rivals.race.RaceManager;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementRewards;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerAdvancements.class)
public abstract class PlayerAdvancementsMixin {
	@Shadow
	private ServerPlayer player;

	@Inject(method = "award", at = @At("RETURN"))
	private void rivals$shareAward(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> cir) {
		RaceManager race = AdvancementRivals.race();
		if (cir.getReturnValueZ() && race != null && !RaceManager.isSyncing() && player.connection != null) {
			race.onCriterionGranted(player, holder, criterion);
		}
	}

	@Inject(method = "revoke", at = @At("RETURN"))
	private void rivals$shareRevoke(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> cir) {
		RaceManager race = AdvancementRivals.race();
		if (cir.getReturnValueZ() && race != null && !RaceManager.isSyncing() && player.connection != null) {
			race.onCriterionRevoked(player, holder, criterion);
		}
	}

	/**
	 * Replaces the vanilla chat announcement: teammates receiving a synced advancement do not
	 * repeat it, and the earner's announcement only reaches players the privacy settings allow.
	 */
	@WrapWithCondition(
		method = "award",
		at = @At(value = "INVOKE", target = "Ljava/util/Optional;ifPresent(Ljava/util/function/Consumer;)V")
	)
	private boolean rivals$announce(Optional<?> display, Consumer<?> action, @Local(argsOnly = true) AdvancementHolder holder) {
		if (RaceManager.isSyncing()) {
			return false;
		}
		RaceManager race = AdvancementRivals.race();
		if (race == null || player.connection == null || display.isEmpty()) {
			return true;
		}
		race.announce(player, holder, (DisplayInfo) display.get());
		return false;
	}

	@WrapWithCondition(
		method = "award",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/advancements/AdvancementRewards;grant(Lnet/minecraft/server/level/ServerPlayer;)V")
	)
	private boolean rivals$skipSyncedRewards(AdvancementRewards rewards, ServerPlayer target) {
		RaceManager race = AdvancementRivals.race();
		return !RaceManager.isSyncing() || race == null || race.config().shareRewards;
	}
}
