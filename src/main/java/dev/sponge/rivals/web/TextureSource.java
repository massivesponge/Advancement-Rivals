package dev.sponge.rivals.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.sponge.rivals.AdvancementRivals;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

/**
 * Item icons for the web UI. Mojang's textures can't be shipped with the mod, so the client jar
 * for the running version is downloaded from Mojang once and textures are read from it.
 *
 * Item icons are rendered to PNGs on the server by IconRenderer, the way the game draws them in
 * the inventory, and cached in memory.
 */
public class TextureSource {
	private static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

	private final Path cacheDir;
	private final String version;
	private volatile @Nullable ZipFile jar;
	private final Map<String, byte[]> icons = new ConcurrentHashMap<>();
	private final IconRenderer renderer = new IconRenderer(this::read);

	public TextureSource(Path cacheDir, String version) {
		this.cacheDir = cacheDir;
		this.version = version;
	}

	public boolean isReady() {
		return jar != null;
	}

	/** Downloads (if needed) and opens the client jar. Blocking; run off the server thread. */
	public void load() throws IOException, InterruptedException {
		Path file = cacheDir.resolve("client-" + version + ".jar");
		if (!Files.exists(file)) {
			download(file);
		}
		jar = new ZipFile(file.toFile());
		AdvancementRivals.LOGGER.info("Loaded textures from {}", file);
	}

	private void download(Path target) throws IOException, InterruptedException {
		AdvancementRivals.LOGGER.info("Downloading Minecraft {} client jar for web UI icons", version);
		try (HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
			JsonObject manifest = getJson(http, MANIFEST);
			String versionUrl = null;
			for (JsonElement element : manifest.getAsJsonArray("versions")) {
				JsonObject entry = element.getAsJsonObject();
				if (entry.get("id").getAsString().equals(version)) {
					versionUrl = entry.get("url").getAsString();
				}
			}
			if (versionUrl == null) {
				throw new IOException("Version " + version + " not in Mojang manifest");
			}
			JsonObject client = getJson(http, versionUrl).getAsJsonObject("downloads").getAsJsonObject("client");
			Files.createDirectories(target.getParent());
			Path temp = target.resolveSibling(target.getFileName() + ".part");
			http.send(HttpRequest.newBuilder(URI.create(client.get("url").getAsString())).build(), HttpResponse.BodyHandlers.ofFile(temp));
			String expected = client.get("sha1").getAsString();
			String actual = sha1(temp);
			if (!expected.equalsIgnoreCase(actual)) {
				Files.deleteIfExists(temp);
				throw new IOException("Client jar checksum mismatch");
			}
			Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static JsonObject getJson(HttpClient http, String url) throws IOException, InterruptedException {
		HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
		if (response.statusCode() != 200) {
			throw new IOException("HTTP " + response.statusCode() + " for " + url);
		}
		return JsonParser.parseString(response.body()).getAsJsonObject();
	}

	private static String sha1(Path file) throws IOException {
		try (InputStream in = Files.newInputStream(file)) {
			MessageDigest digest = MessageDigest.getInstance("SHA-1");
			byte[] buffer = new byte[1 << 16];
			int read;
			while ((read = in.read(buffer)) > 0) {
				digest.update(buffer, 0, read);
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** PNG bytes for a texture path like "block/dirt", or null. */
	public byte @Nullable [] texture(String path) {
		if (!path.matches("[a-z0-9_./-]+") || path.contains("..")) {
			return null;
		}
		return read("assets/minecraft/textures/" + path + ".png");
	}

	private byte @Nullable [] read(String entryName) {
		ZipFile zip = jar;
		if (zip == null) {
			return null;
		}
		try {
			ZipEntry entry = zip.getEntry(entryName);
			if (entry == null) {
				return null;
			}
			try (InputStream in = zip.getInputStream(entry)) {
				return in.readAllBytes();
			}
		} catch (IOException e) {
			return null;
		}
	}

	/** Rendered inventory icon (PNG, IconRenderer.SIZE square) for an item id like "minecraft:chest", or null. */
	public byte @Nullable [] icon(String itemId) {
		if (!isReady() || !itemId.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || itemId.contains("..")) {
			return null;
		}
		byte[] cached = icons.get(itemId);
		if (cached != null) {
			return cached.length == 0 ? null : cached;
		}
		byte[] png;
		try {
			png = renderer.render(itemId);
		} catch (IOException | RuntimeException e) {
			AdvancementRivals.LOGGER.debug("Could not render icon for {}", itemId, e);
			png = null;
		}
		icons.put(itemId, png == null ? new byte[0] : png);
		return png;
	}
}
