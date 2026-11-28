package dev.sponge.wight.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.sponge.wight.Wight;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

/**
 * Item icons for the web UI. Mojang's textures can't be shipped with the mod, so the client jar
 * for the running version is downloaded from Mojang once and textures are read from it.
 *
 * Icons are described to the browser as either a flat stack of texture layers or an isometric
 * cube with top/left/right faces; the page renders them with CSS.
 */
public class TextureSource {
	private static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
	private static final int GRASS_TINT = 0x7CBD6B;
	private static final int FOLIAGE_TINT = 0x48B518;
	private static final List<String> MODEL_KEYS = List.of("fallback", "on_false", "model", "base", "models", "cases", "entries", "on_true");

	private final Path cacheDir;
	private final String version;
	private volatile @Nullable ZipFile jar;
	private final Map<String, JsonObject> icons = new ConcurrentHashMap<>();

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
		Wight.LOGGER.info("Loaded textures from {}", file);
	}

	private void download(Path target) throws IOException, InterruptedException {
		Wight.LOGGER.info("Downloading Minecraft {} client jar for web UI icons", version);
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

	private @Nullable JsonObject readJson(String entryName) {
		byte[] bytes = read(entryName);
		if (bytes == null) {
			return null;
		}
		try {
			return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (RuntimeException e) {
			return null;
		}
	}

	private boolean hasTexture(String path) {
		ZipFile zip = jar;
		return zip != null && zip.getEntry("assets/minecraft/textures/" + path + ".png") != null;
	}

	/** Icon description for an item id like "minecraft:grass_block", or null if unknown. */
	public @Nullable JsonObject icon(String itemId) {
		if (!isReady()) {
			return null;
		}
		JsonObject cached = icons.get(itemId);
		if (cached != null) {
			return cached.size() == 0 ? null : cached;
		}
		JsonObject icon;
		try {
			icon = resolveIcon(itemId);
		} catch (RuntimeException e) {
			Wight.LOGGER.debug("Could not resolve icon for {}", itemId, e);
			icon = null;
		}
		icons.put(itemId, icon == null ? new JsonObject() : icon);
		return icon;
	}

	private @Nullable JsonObject resolveIcon(String itemId) {
		String path = stripNamespace(itemId);
		JsonObject itemDef = readJson("assets/minecraft/items/" + path + ".json");
		JsonObject modelRef = itemDef == null ? null : findModel(itemDef.get("model"));
		String modelId = modelRef == null ? "item/" + path : stripNamespace(
			modelRef.has("model") && modelRef.get("model").isJsonPrimitive() ? modelRef.get("model").getAsString() : modelRef.get("base").getAsString()
		);
		List<Integer> tints = modelRef == null ? List.of() : tints(modelRef);

		List<JsonObject> chain = modelChain(modelId);
		if (chain.isEmpty()) {
			return flatFromTexture(path.startsWith("block/") ? path : "item/" + path);
		}
		Map<String, String> textures = new LinkedHashMap<>();
		JsonArray elements = null;
		for (int i = chain.size() - 1; i >= 0; i--) {
			JsonObject model = chain.get(i);
			if (model.has("textures")) {
				for (Map.Entry<String, JsonElement> e : model.getAsJsonObject("textures").entrySet()) {
					if (e.getValue().isJsonPrimitive()) {
						textures.put(e.getKey(), e.getValue().getAsString());
					}
				}
			}
		}
		for (JsonObject model : chain) {
			if (model.has("elements")) {
				elements = model.getAsJsonArray("elements");
				break;
			}
		}

		if (elements != null) {
			JsonObject cube = cube(elements, textures, tints);
			if (cube != null) {
				return cube;
			}
		}

		JsonArray layers = new JsonArray();
		for (int i = 0; i < 5; i++) {
			String texture = resolveTexture(textures, "layer" + i);
			if (texture != null) {
				layers.add(layer(texture, i < tints.size() ? tints.get(i) : null));
			}
		}
		if (layers.isEmpty()) {
			String particle = resolveTexture(textures, "particle");
			if (particle != null) {
				layers.add(layer(particle, null));
			}
		}
		if (layers.isEmpty()) {
			return null;
		}
		JsonObject flat = new JsonObject();
		flat.addProperty("type", "flat");
		flat.add("layers", layers);
		return flat;
	}

	private @Nullable JsonObject flatFromTexture(String texture) {
		if (!hasTexture(texture)) {
			return null;
		}
		JsonObject flat = new JsonObject();
		flat.addProperty("type", "flat");
		JsonArray layers = new JsonArray();
		layers.add(layer(texture, null));
		flat.add("layers", layers);
		return flat;
	}

	/** Builds a cube icon if the model has at least one full 16x16x16 element. */
	private @Nullable JsonObject cube(JsonArray elements, Map<String, String> textures, List<Integer> tints) {
		JsonArray top = new JsonArray();
		JsonArray left = new JsonArray();
		JsonArray right = new JsonArray();
		for (JsonElement element : elements) {
			JsonObject el = element.getAsJsonObject();
			if (!isFullCube(el) || !el.has("faces")) {
				continue;
			}
			JsonObject faces = el.getAsJsonObject("faces");
			addFace(faces, "up", textures, tints, top);
			addFace(faces, "north", textures, tints, left);
			addFace(faces, "east", textures, tints, right);
		}
		if (top.isEmpty() || left.isEmpty() || right.isEmpty()) {
			return null;
		}
		JsonObject cube = new JsonObject();
		cube.addProperty("type", "cube");
		cube.add("top", top);
		cube.add("left", left);
		cube.add("right", right);
		return cube;
	}

	private void addFace(JsonObject faces, String side, Map<String, String> textures, List<Integer> tints, JsonArray out) {
		if (!faces.has(side)) {
			return;
		}
		JsonObject face = faces.getAsJsonObject(side);
		String texture = resolveTexture(textures, face.get("texture").getAsString());
		if (texture == null) {
			return;
		}
		Integer tint = null;
		if (face.has("tintindex")) {
			int index = face.get("tintindex").getAsInt();
			tint = index >= 0 && index < tints.size() ? tints.get(index) : GRASS_TINT;
		}
		out.add(layer(texture, tint));
	}

	private static boolean isFullCube(JsonObject el) {
		JsonArray from = el.getAsJsonArray("from");
		JsonArray to = el.getAsJsonArray("to");
		for (int i = 0; i < 3; i++) {
			if (from.get(i).getAsFloat() != 0 || to.get(i).getAsFloat() != 16) {
				return false;
			}
		}
		return true;
	}

	private JsonObject layer(String texture, @Nullable Integer tint) {
		JsonObject layer = new JsonObject();
		layer.addProperty("t", texture);
		if (tint != null) {
			layer.addProperty("c", String.format("#%06x", tint & 0xFFFFFF));
		}
		return layer;
	}

	private @Nullable String resolveTexture(Map<String, String> textures, String key) {
		String value = key.startsWith("#") ? key : "#" + key;
		for (int depth = 0; depth < 10 && value != null && value.startsWith("#"); depth++) {
			value = textures.get(value.substring(1));
		}
		if (value == null) {
			return null;
		}
		String texture = stripNamespace(value);
		return hasTexture(texture) ? texture : null;
	}

	private List<JsonObject> modelChain(String modelId) {
		List<JsonObject> chain = new ArrayList<>();
		String current = modelId;
		while (current != null && chain.size() < 12) {
			JsonObject model = readJson("assets/minecraft/models/" + stripNamespace(current) + ".json");
			if (model == null) {
				break;
			}
			chain.add(model);
			current = model.has("parent") ? model.get("parent").getAsString() : null;
		}
		return chain;
	}

	/** Finds the first plain model reference in an item model definition. */
	private static @Nullable JsonObject findModel(@Nullable JsonElement element) {
		if (element == null) {
			return null;
		}
		if (element.isJsonArray()) {
			for (JsonElement child : element.getAsJsonArray()) {
				JsonObject found = findModel(child);
				if (found != null) {
					return found;
				}
			}
			return null;
		}
		if (!element.isJsonObject()) {
			return null;
		}
		JsonObject object = element.getAsJsonObject();
		String type = object.has("type") ? stripNamespace(object.get("type").getAsString()) : "";
		if (type.equals("model") && object.has("model") && object.get("model").isJsonPrimitive()) {
			return object;
		}
		if (type.equals("special") && object.has("base")) {
			return object;
		}
		for (String key : MODEL_KEYS) {
			JsonObject found = findModel(object.get(key));
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	private static List<Integer> tints(JsonObject modelRef) {
		List<Integer> out = new ArrayList<>();
		if (!modelRef.has("tints")) {
			return out;
		}
		for (JsonElement element : modelRef.getAsJsonArray("tints")) {
			JsonObject tint = element.getAsJsonObject();
			String type = stripNamespace(tint.get("type").getAsString());
			int color = switch (type) {
				case "grass" -> GRASS_TINT;
				case "foliage" -> FOLIAGE_TINT;
				default -> tint.has("value") ? tint.get("value").getAsInt() : tint.has("default") ? tint.get("default").getAsInt() : 0xFFFFFF;
			};
			out.add(color);
		}
		return out;
	}

	private static String stripNamespace(String id) {
		int colon = id.indexOf(':');
		return colon < 0 ? id : id.substring(colon + 1);
	}
}
