package dev.sponge.rivals.web;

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
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/**
 * Routes: static files from /web in the mod jar, /api/login, /api/state, /tex/<path> textures and /icon/<namespace>/<item> rendered item icons.
 * /api/state needs the X-Rivals-Viewer (team id, "@spectator" or "@organizer") and
 * X-Rivals-Password headers and answers 401 otherwise.
 */
public class WebHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
	private static final Map<String, String> STATIC_FILES = Map.of(
		"/", "index.html",
		"/index.html", "index.html",
		"/style.css", "style.css",
		"/app.js", "app.js",
		"/Monocraft.ttf", "Monocraft.ttf",
		"/favicon.png", "favicon.png",
		"/favicon.ico", "favicon.png"
	);
	private static final Map<String, byte[]> STATIC_CACHE = new ConcurrentHashMap<>();
	/**
	 * Part of the state ETag. The race version restarts at 1 with the server, so without it a
	 * browser could revalidate a cached response from an earlier run and keep showing old data.
	 */
	private static final String BOOT_ID = Long.toString(System.currentTimeMillis(), 36);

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

		if (path.equals("/api/state") || path.equals("/api/login")) {
			boolean state = path.equals("/api/state");
			FullHttpRequest retained = request.retain();
			WebServer.ensureFresh().whenComplete((ignored, error) -> ctx.executor().execute(() -> {
				try {
					if (state) {
						sendState(ctx, retained);
					} else {
						sendJson(ctx, retained, WebServer.snapshot().loginJson());
					}
				} finally {
					retained.release();
				}
			}));
			return;
		}

		if (path.startsWith("/icon/") && path.endsWith(".png")) {
			TextureSource textures = WebServer.textures();
			String id = path.substring(6, path.length() - 4);
			int slash = id.indexOf('/');
			byte[] png = textures == null || slash < 0 ? null : textures.icon(id.substring(0, slash) + ":" + id.substring(slash + 1));
			if (png == null) {
				send(ctx, request, status(HttpResponseStatus.NOT_FOUND));
				return;
			}
			FullHttpResponse response = ok(png, "image/png");
			response.headers().set(HttpHeaderNames.CACHE_CONTROL, "public, max-age=86400");
			send(ctx, request, response);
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

	private static void sendState(ChannelHandlerContext ctx, FullHttpRequest request) {
		WebServer.Snapshot snapshot = WebServer.snapshot();
		String viewer = header(request, "X-Rivals-Viewer");
		String json = snapshot.stateFor(viewer, header(request, "X-Rivals-Password"));
		if (json == null) {
			send(ctx, request, status(HttpResponseStatus.UNAUTHORIZED));
			return;
		}
		String etag = "\"" + viewer + "-" + BOOT_ID + "-" + snapshot.version() + "\"";
		FullHttpResponse response;
		if (etag.equals(request.headers().get(HttpHeaderNames.IF_NONE_MATCH))) {
			response = status(HttpResponseStatus.NOT_MODIFIED);
			response.content().clear();
		} else {
			response = ok(json.getBytes(StandardCharsets.UTF_8), "application/json; charset=utf-8");
		}
		response.headers().set(HttpHeaderNames.ETAG, etag);
		response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-cache");
		send(ctx, request, response);
	}

	private static void sendJson(ChannelHandlerContext ctx, FullHttpRequest request, String json) {
		FullHttpResponse response = ok(json.getBytes(StandardCharsets.UTF_8), "application/json; charset=utf-8");
		response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-cache");
		send(ctx, request, response);
	}

	/** Header values are URI-encoded by the web UI so any characters survive. */
	private static @Nullable String header(FullHttpRequest request, String name) {
		String value = request.headers().get(name);
		if (value == null) {
			return null;
		}
		try {
			return URLDecoder.decode(value, StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static byte @Nullable [] staticFile(String name) {
		String devDir = System.getProperty("rivals.webDir");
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
		if (file.endsWith(".png")) {
			return "image/png";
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
