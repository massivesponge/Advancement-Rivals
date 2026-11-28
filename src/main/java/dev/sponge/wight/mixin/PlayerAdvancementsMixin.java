package dev.sponge.wight.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.sponge.wight.Wight;
import dev.sponge.wight.race.RaceManager;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementRewards;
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
	private void wight$shareAward(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> cir) {
		RaceManager race = Wight.race();
		if (cir.getReturnValueZ() && race != null && !RaceManager.isSyncing() && player.connection != null) {
			race.onCriterionGranted(player, holder, criterion);
		}
	}

	@Inject(method = "revoke", at = @At("RETURN"))
	private void wight$shareRevoke(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> cir) {
		RaceManager race = Wight.race();
		if (cir.getReturnValueZ() && race != null && !RaceManager.isSyncing() && player.connection != null) {
			race.onCriterionRevoked(player, holder, criterion);
		}
	}

	/** Teammates receiving a synced advancement should not each repeat the chat announcement. */
	@WrapWithCondition(
		method = "award",
		at = @At(value = "INVOKE", target = "Ljava/util/Optional;ifPresent(Ljava/util/function/Consumer;)V")
	)
	private boolean wight$skipSyncedAnnouncement(Optional<?> display, Consumer<?> action) {
		return !RaceManager.isSyncing();
	}

	@WrapWithCondition(
		method = "award",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/advancements/AdvancementRewards;grant(Lnet/minecraft/server/level/ServerPlayer;)V")
	)
	private boolean wight$skipSyncedRewards(AdvancementRewards rewards, ServerPlayer target) {
		RaceManager race = Wight.race();
		return !RaceManager.isSyncing() || race == null || race.config().shareRewards;
	}
}
