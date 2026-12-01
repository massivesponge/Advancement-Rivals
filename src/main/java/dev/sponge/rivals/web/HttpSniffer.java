package dev.sponge.rivals.web;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.ByteToMessageDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * First handler on every connection to the Minecraft port. Looks at the first bytes: if they are
 * an HTTP request line the Minecraft handlers are swapped out for the web server, otherwise this
 * handler removes itself and Minecraft sees the untouched byte stream.
 *
 * A Minecraft handshake starts with a VarInt length followed by packet id 0x00 and the legacy
 * ping starts with 0xFE, so a four byte ASCII method like "GET " can never be a valid login.
 */
public class HttpSniffer extends ByteToMessageDecoder {
	public static final String NAME = "rivals_http_sniffer";
	private static final List<String> METHODS = List.of("GET ", "HEAD", "POST", "PUT ", "OPTI", "DELE");

	private static volatile boolean enabled;

	public static boolean isEnabled() {
		return enabled;
	}

	public static void setEnabled(boolean value) {
		enabled = value;
	}

	@Override
	protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
		if (!in.isReadable()) {
			return;
		}
		char first = (char) in.getByte(in.readerIndex());
		boolean couldBeHttp = METHODS.stream().anyMatch(m -> m.charAt(0) == first);
		if (couldBeHttp && in.readableBytes() < 4) {
			return;
		}
		String prefix = couldBeHttp ? in.toString(in.readerIndex(), 4, StandardCharsets.US_ASCII) : "";
		ChannelPipeline pipeline = ctx.pipeline();
		if (enabled && METHODS.contains(prefix)) {
			for (String name : pipeline.names()) {
				if (!name.equals(NAME) && pipeline.context(name) != null) {
					pipeline.remove(name);
				}
			}
			WebServer.addHttpHandlers(pipeline);
		}
		// Removing a ByteToMessageDecoder hands any buffered bytes to the next handler.
		pipeline.remove(this);
	}
}
