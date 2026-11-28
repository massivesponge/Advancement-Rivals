package dev.sponge.wight.web;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.timeout.IdleStateEvent;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/** Routes: static files from /web in the mod jar, /api/state, and /tex/<path> textures. */
public class WebHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
	private static final Map<String, String> STATIC_FILES = Map.of(
		"/", "index.html",
		"/index.html", "index.html",
		"/style.css", "style.css",
		"/app.js", "app.js",
		"/Monocraft.ttf", "Monocraft.ttf"
	);
	private static final Map<String, byte[]> STATIC_CACHE = new ConcurrentHashMap<>();

	@Override
	protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
		if (!request.decoderResult().isSuccess()) {
			send(ctx, request, status(HttpResponseStatus.BAD_REQUEST));
			return;
		}
		if (request.method() != HttpMethod.GET && request.method() != HttpMethod.HEAD) {
			send(ctx, request, status(HttpResponseStatus.METHOD_NOT_ALLOWED));
			return;
		}
		String path = request.uri();
		int query = path.indexOf('?');
		if (query >= 0) {
			path = path.substring(0, query);
		}

		if (path.equals("/api/state")) {
			String ifNoneMatch = request.headers().get(HttpHeaderNames.IF_NONE_MATCH);
			FullHttpRequest retained = request.retain();
			WebServer.ensureFresh().whenComplete((ignored, error) -> ctx.executor().execute(() -> {
				try {
					sendState(ctx, retained, ifNoneMatch);
				} finally {
					retained.release();
				}
			}));
			return;
		}

		if (path.startsWith("/tex/") && path.endsWith(".png")) {
			TextureSource textures = WebServer.textures();
			byte[] png = textures == null ? null : textures.texture(path.substring(5, path.length() - 4));
			if (png == null) {
				send(ctx, request, status(HttpResponseStatus.NOT_FOUND));
				return;
			}
			FullHttpResponse response = ok(png, "image/png");
			response.headers().set(HttpHeaderNames.CACHE_CONTROL, "public, max-age=86400");
			send(ctx, request, response);
			return;
		}

		String file = STATIC_FILES.get(path);
		byte[] body = file == null ? null : staticFile(file);
		if (body == null) {
			send(ctx, request, status(HttpResponseStatus.NOT_FOUND));
			return;
		}
		FullHttpResponse response = ok(body, contentType(file));
		response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-cache");
		send(ctx, request, response);
	}

	private static void sendState(ChannelHandlerContext ctx, FullHttpRequest request, @Nullable String ifNoneMatch) {
		String etag = "\"" + WebServer.stateVersion() + "\"";
		FullHttpResponse response;
		if (etag.equals(ifNoneMatch)) {
			response = status(HttpResponseStatus.NOT_MODIFIED);
			response.content().clear();
		} else {
			response = ok(WebServer.stateJson().getBytes(StandardCharsets.UTF_8), "application/json; charset=utf-8");
		}
		response.headers().set(HttpHeaderNames.ETAG, etag);
		response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-cache");
		send(ctx, request, response);
	}

	private static byte @Nullable [] staticFile(String name) {
		String devDir = System.getProperty("wight.webDir");
		if (devDir != null) {
			try {
				return java.nio.file.Files.readAllBytes(java.nio.file.Path.of(devDir, name));
			} catch (IOException e) {
				return null;
			}
		}
		return STATIC_CACHE.computeIfAbsent(name, n -> {
			try (InputStream in = WebHandler.class.getResourceAsStream("/web/" + n)) {
				return in == null ? null : in.readAllBytes();
			} catch (IOException e) {
				return null;
			}
		});
	}

	private static String contentType(String file) {
		if (file.endsWith(".html")) {
			return "text/html; charset=utf-8";
		}
		if (file.endsWith(".css")) {
			return "text/css; charset=utf-8";
		}
		if (file.endsWith(".js")) {
			return "text/javascript; charset=utf-8";
		}
		if (file.endsWith(".ttf")) {
			return "font/ttf";
		}
		return "application/octet-stream";
	}

	private static FullHttpResponse ok(byte[] body, String contentType) {
		FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer(body));
		response.headers().set(HttpHeaderNames.CONTENT_TYPE, contentType);
		return response;
	}

	private static FullHttpResponse status(HttpResponseStatus status) {
		byte[] body = status.toString().getBytes(StandardCharsets.UTF_8);
		FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, Unpooled.wrappedBuffer(body));
		response.headers().set(HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=utf-8");
		return response;
	}

	private static void send(ChannelHandlerContext ctx, FullHttpRequest request, FullHttpResponse response) {
		HttpUtil.setContentLength(response, response.content().readableBytes());
		HttpUtil.setKeepAlive(response, HttpUtil.isKeepAlive(request));
		if (request.method() == HttpMethod.HEAD) {
			response.content().clear();
		}
		ctx.writeAndFlush(response);
	}

	@Override
	public void userEventTriggered(ChannelHandlerContext ctx, Object event) throws Exception {
		if (event instanceof IdleStateEvent) {
			ctx.close();
			return;
		}
		super.userEventTriggered(ctx, event);
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
		ctx.close();
	}
}
