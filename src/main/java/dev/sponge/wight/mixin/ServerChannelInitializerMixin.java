package dev.sponge.wight.mixin;

import dev.sponge.wight.web.HttpSniffer;
import io.netty.channel.Channel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The anonymous ChannelInitializer for the Minecraft TCP listener. */
@Mixin(targets = "net.minecraft.server.network.ServerConnectionListener$1")
public abstract class ServerChannelInitializerMixin {
	@Inject(method = "initChannel", at = @At("TAIL"))
	private void wight$addHttpSniffer(Channel channel, CallbackInfo ci) {
		if (HttpSniffer.isEnabled()) {
			channel.pipeline().addFirst(HttpSniffer.NAME, new HttpSniffer());
		}
	}
}
