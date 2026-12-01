package dev.sponge.rivals.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import net.minecraft.world.item.DyeColor;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Software renderer for inventory item icons, following the vanilla GUI item pipeline:
 * item definition, model display transform ("gui"), block model elements or special entity
 * models, and the vanilla item lighting. Produces a SIZE x SIZE PNG (16 GUI pixels at 4x).
 */
final class IconRenderer {
	static final int SIZE = 64;
	private static final int GRASS_TINT = 0x7CBD6B;
	private static final int FOLIAGE_TINT = 0x48B518;
	private static final float CUTOUT = 0.1f;

	// Light directions and formula from vanilla Lighting.java and shaders/include/light.glsl.
	private static final Vector3f LIGHT_0 = new Vector3f(0.2f, 1.0f, -0.7f).normalize();
	private static final Vector3f LIGHT_1 = new Vector3f(-0.2f, 1.0f, 0.7f).normalize();
	private static final Vector3f[] FLAT_LIGHTS = lights(new Matrix4f().rotationY((float) (-Math.PI / 8)).rotateX((float) (Math.PI * 3.0 / 4.0)));
	private static final Vector3f[] SIDE_LIGHTS = lights(new Matrix4f()
		.scaling(1.0f, -1.0f, 1.0f)
		.rotateYXZ(1.0821041f, 3.2375858f, 0.0f)
		.rotateYXZ((float) (-Math.PI / 8), (float) (Math.PI * 3.0 / 4.0), 0.0f));

	interface Assets {
		byte @Nullable [] read(String entryName);
	}

	private final Assets assets;
	private final Map<String, Texture> textureCache = new HashMap<>();

	IconRenderer(Assets assets) {
		this.assets = assets;
	}

	/** PNG bytes for an item id like "minecraft:chest", or null if it can't be rendered. */
	synchronized byte @Nullable [] render(String itemId) throws IOException {
		JsonObject itemDef = json("assets/minecraft/items/" + stripNamespace(itemId) + ".json");
		if (itemDef == null) {
			return null;
		}
		List<Layer> layers = new ArrayList<>();
		resolveItemModel(itemDef.get("model"), new Matrix4f(), layers);
		Canvas canvas = new Canvas();
		for (Layer layer : layers) {
			drawLayer(canvas, layer);
		}
		return canvas.isEmpty() ? null : canvas.toPng();
	}

	// ---- item definitions ----

	private record Layer(String model, List<Integer> tints, Matrix4f local, @Nullable JsonObject special) {
	}

	private void resolveItemModel(@Nullable JsonElement element, Matrix4f parent, List<Layer> out) {
		if (element == null || !element.isJsonObject()) {
			return;
		}
		JsonObject node = element.getAsJsonObject();
		Matrix4f local = node.has("transformation") ? new Matrix4f(parent).mul(transformation(node.get("transformation"))) : parent;
		String type = node.has("type") ? stripNamespace(node.get("type").getAsString()) : "";
		switch (type) {
			case "model" -> out.add(new Layer(node.get("model").getAsString(), tints(node), local, null));
			case "special" -> out.add(new Layer(node.get("base").getAsString(), List.of(), local, node.getAsJsonObject("model")));
			case "composite" -> {
				for (JsonElement child : node.getAsJsonArray("models")) {
					resolveItemModel(child, local, out);
				}
			}
			case "condition" -> resolveItemModel(node.get("on_false"), local, out);
			case "select" -> resolveItemModel(selectCase(node), local, out);
			case "range_dispatch" -> {
				JsonArray entries = node.getAsJsonArray("entries");
				JsonElement chosen = node.has("fallback") ? node.get("fallback")
					: entries != null && !entries.isEmpty() ? entries.get(0).getAsJsonObject().get("model") : null;
				resolveItemModel(chosen, local, out);
			}
			default -> {
			}
		}
	}

	/** Display context selects use the "gui" case; anything else uses the fallback. */
	private static @Nullable JsonElement selectCase(JsonObject node) {
		JsonArray cases = node.getAsJsonArray("cases");
		boolean displayContext = node.has("property") && stripNamespace(node.get("property").getAsString()).equals("display_context");
		if (displayContext && cases != null) {
			for (JsonElement element : cases) {
				JsonObject entry = element.getAsJsonObject();
				JsonElement when = entry.get("when");
				boolean gui = when.isJsonArray()
					? when.getAsJsonArray().asList().stream().anyMatch(w -> w.getAsString().equals("gui"))
					: when.getAsString().equals("gui");
				if (gui) {
					return entry.get("model");
				}
			}
		}
		if (node.has("fallback")) {
			return node.get("fallback");
		}
		return cases != null && !cases.isEmpty() ? cases.get(0).getAsJsonObject().get("model") : null;
	}

	private static List<Integer> tints(JsonObject node) {
		List<Integer> out = new ArrayList<>();
		if (!node.has("tints")) {
			return out;
		}
		for (JsonElement element : node.getAsJsonArray("tints")) {
			JsonObject tint = element.getAsJsonObject();
			String type = stripNamespace(tint.get("type").getAsString());
			int color = switch (type) {
				case "grass" -> GRASS_TINT;
				case "foliage", "dry_foliage" -> FOLIAGE_TINT;
				default -> tint.has("value") ? colorOf(tint.get("value")) : tint.has("default") ? colorOf(tint.get("default")) : 0xFFFFFF;
			};
			out.add(color);
		}
		return out;
	}

	private static int colorOf(JsonElement value) {
		if (value.isJsonArray()) {
			JsonArray rgb = value.getAsJsonArray();
			return (Math.round(rgb.get(0).getAsFloat() * 255) << 16) | (Math.round(rgb.get(1).getAsFloat() * 255) << 8) | Math.round(rgb.get(2).getAsFloat() * 255);
		}
		return value.getAsInt();
	}

	/** Vanilla Transformation: translation * left_rotation * scale * right_rotation, or a 4x4 row-major matrix. */
	private static Matrix4f transformation(JsonElement element) {
		if (element.isJsonArray()) {
			JsonArray m = element.getAsJsonArray();
			float[] values = new float[16];
			for (int i = 0; i < 16; i++) {
				values[i] = m.get(i).getAsFloat();
			}
			return new Matrix4f().set(values).transpose();
		}
		JsonObject t = element.getAsJsonObject();
		Vector3f translation = vec(t.get("translation"), 0);
		Vector3f scale = vec(t.get("scale"), 1);
		return new Matrix4f()
			.translate(translation)
			.rotate(rotation(t.get("left_rotation")))
			.scale(scale)
			.rotate(rotation(t.get("right_rotation")));
	}

	private static Quaternionf rotation(@Nullable JsonElement element) {
		if (element == null) {
			return new Quaternionf();
		}
		if (element.isJsonArray()) {
			JsonArray q = element.getAsJsonArray();
			return new Quaternionf(q.get(0).getAsFloat(), q.get(1).getAsFloat(), q.get(2).getAsFloat(), q.get(3).getAsFloat()).normalize();
		}
		JsonObject axisAngle = element.getAsJsonObject();
		Vector3f axis = vec(axisAngle.get("axis"), 0).normalize();
		return new Quaternionf().rotationAxis(axisAngle.get("angle").getAsFloat(), axis);
	}

	// ---- models ----

	private record ResolvedModel(Map<String, String> textures, @Nullable JsonArray elements, @Nullable JsonObject gui, boolean sideLit, boolean generated) {
	}

	private @Nullable ResolvedModel resolveModel(String modelId) {
		List<JsonObject> chain = new ArrayList<>();
		boolean generated = false;
		String current = modelId;
		while (current != null && chain.size() < 16) {
			String path = stripNamespace(current);
			if (path.equals("builtin/generated")) {
				generated = true;
				break;
			}
			JsonObject model = json("assets/minecraft/models/" + path + ".json");
			if (model == null) {
				break;
			}
			chain.add(model);
			current = model.has("parent") ? model.get("parent").getAsString() : null;
		}
		if (chain.isEmpty()) {
			return null;
		}
		Map<String, String> textures = new LinkedHashMap<>();
		JsonArray elements = null;
		JsonObject gui = null;
		String guiLight = null;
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
			if (elements == null && model.has("elements")) {
				elements = model.getAsJsonArray("elements");
			}
			if (gui == null && model.has("display") && model.getAsJsonObject("display").has("gui")) {
				gui = model.getAsJsonObject("display").getAsJsonObject("gui");
			}
			if (guiLight == null && model.has("gui_light")) {
				guiLight = model.get("gui_light").getAsString();
			}
		}
		return new ResolvedModel(textures, elements, gui, !"front".equals(guiLight), generated && elements == null);
	}

	private void drawLayer(Canvas canvas, Layer layer) {
		ResolvedModel model = resolveModel(layer.model());
		if (model == null) {
			return;
		}
		// ItemTransform.apply for the "gui" context, then the item definition's own transformation.
		Matrix4f pose = displayTransform(model.gui()).mul(layer.local());
		Vector3f[] lights = model.sideLit() ? SIDE_LIGHTS : FLAT_LIGHTS;
		List<Quad> quads = new ArrayList<>();
		if (layer.special() != null) {
			if (!special(layer.special(), pose, quads)) {
				String particle = resolveTexture(model.textures(), "particle");
				if (particle != null) {
					generated(List.of(particle), List.of(), pose, quads);
				}
			}
		} else if (model.generated()) {
			List<String> layerTextures = new ArrayList<>();
			for (int i = 0; i < 5; i++) {
				String texture = resolveTexture(model.textures(), "layer" + i);
				if (texture == null) {
					break;
				}
				layerTextures.add(texture);
			}
			generated(layerTextures, layer.tints(), pose, quads);
		} else if (model.elements() != null) {
			for (JsonElement element : model.elements()) {
				element(element.getAsJsonObject(), model.textures(), layer.tints(), pose, quads);
			}
		}
		canvas.draw(quads, lights);
	}

	private static Matrix4f displayTransform(@Nullable JsonObject gui) {
		Matrix4f pose = new Matrix4f();
		if (gui != null) {
			Vector3f translation = vec(gui.get("translation"), 0).mul(0.0625f);
			translation.set(clamp(translation.x, 5), clamp(translation.y, 5), clamp(translation.z, 5));
			Vector3f rotation = vec(gui.get("rotation"), 0).mul((float) (Math.PI / 180.0));
			Vector3f scale = vec(gui.get("scale"), 1);
			scale.set(clamp(scale.x, 4), clamp(scale.y, 4), clamp(scale.z, 4));
			pose.translate(translation).rotate(new Quaternionf().rotationXYZ(rotation.x, rotation.y, rotation.z)).scale(scale);
		}
		return pose.translate(-0.5f, -0.5f, -0.5f);
	}

	/** item/generated: each layer is a 16x16 quad facing the viewer (the extruded edges are not visible in the GUI). */
	private void generated(List<String> layerTextures, List<Integer> tints, Matrix4f pose, List<Quad> out) {
		for (int i = 0; i < layerTextures.size(); i++) {
			Texture texture = texture(layerTextures.get(i));
			if (texture == null) {
				continue;
			}
			int tint = i < tints.size() ? tints.get(i) : 0xFFFFFF;
			float z = 8.5f / 16f;
			float w = texture.width;
			float h = texture.height;
			out.add(Quad.of(pose, texture, tint, new Vector3f(0, 0, 1),
				new float[][] {{0, 1, z, 0, 0}, {1, 1, z, w, 0}, {1, 0, z, w, h}, {0, 0, z, 0, h}}));
		}
	}

	// Corner layout per face (top-left, top-right, bottom-right, bottom-left seen from outside), as indexes into
	// {from, to} per axis: 0 = from, 1 = to.
	private static final Map<String, int[][]> FACE_CORNERS = Map.of(
		"north", new int[][] {{1, 1, 0}, {0, 1, 0}, {0, 0, 0}, {1, 0, 0}},
		"south", new int[][] {{0, 1, 1}, {1, 1, 1}, {1, 0, 1}, {0, 0, 1}},
		"west", new int[][] {{0, 1, 0}, {0, 1, 1}, {0, 0, 1}, {0, 0, 0}},
		"east", new int[][] {{1, 1, 1}, {1, 1, 0}, {1, 0, 0}, {1, 0, 1}},
		"up", new int[][] {{0, 1, 0}, {1, 1, 0}, {1, 1, 1}, {0, 1, 1}},
		"down", new int[][] {{0, 0, 1}, {1, 0, 1}, {1, 0, 0}, {0, 0, 0}}
	);
	private static final Map<String, Vector3f> FACE_NORMALS = Map.of(
		"north", new Vector3f(0, 0, -1), "south", new Vector3f(0, 0, 1),
		"west", new Vector3f(-1, 0, 0), "east", new Vector3f(1, 0, 0),
		"up", new Vector3f(0, 1, 0), "down", new Vector3f(0, -1, 0)
	);

	private void element(JsonObject element, Map<String, String> textures, List<Integer> tints, Matrix4f pose, List<Quad> out) {
		Vector3f from = vec(element.get("from"), 0);
		Vector3f to = vec(element.get("to"), 16);
		Matrix4f elementPose = new Matrix4f(pose).scale(1 / 16f);
		if (element.has("rotation")) {
			JsonObject rotation = element.getAsJsonObject("rotation");
			Vector3f origin = vec(rotation.get("origin"), 8);
			float angle = rotation.has("angle") ? rotation.get("angle").getAsFloat() : 0;
			String axis = rotation.has("axis") ? rotation.get("axis").getAsString() : "y";
			float radians = (float) Math.toRadians(angle);
			Vector3f axisVec = switch (axis) {
				case "x" -> new Vector3f(1, 0, 0);
				case "z" -> new Vector3f(0, 0, 1);
				default -> new Vector3f(0, 1, 0);
			};
			elementPose.translate(origin).rotate(new Quaternionf().rotationAxis(radians, axisVec));
			if (rotation.has("rescale") && rotation.get("rescale").getAsBoolean() && Math.abs(Math.cos(radians)) > 1e-4) {
				float s = (float) (1 / Math.cos(radians));
				elementPose.scale(axis.equals("x") ? 1 : s, axis.equals("y") ? 1 : s, axis.equals("z") ? 1 : s);
			}
			elementPose.translate(-origin.x, -origin.y, -origin.z);
		}
		if (!element.has("faces")) {
			return;
		}
		float[][] bounds = {{from.x, from.y, from.z}, {to.x, to.y, to.z}};
		for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject("faces").entrySet()) {
			String side = entry.getKey();
			int[][] corners = FACE_CORNERS.get(side);
			if (corners == null) {
				continue;
			}
			JsonObject face = entry.getValue().getAsJsonObject();
			String texturePath = resolveTexture(textures, face.get("texture").getAsString());
			Texture texture = texturePath == null ? null : texture(texturePath);
			if (texture == null) {
				continue;
			}
			float[] uv = face.has("uv") ? floats(face.getAsJsonArray("uv")) : defaultUv(side, from, to);
			float su = texture.width / 16f;
			float sv = texture.height / 16f;
			float[][] baseUv = {{uv[0], uv[1]}, {uv[2], uv[1]}, {uv[2], uv[3]}, {uv[0], uv[3]}};
			int turns = face.has("rotation") ? Math.floorMod(face.get("rotation").getAsInt() / 90, 4) : 0;
			float[][] vertices = new float[4][];
			for (int i = 0; i < 4; i++) {
				float[] corner = {bounds[corners[i][0]][0], bounds[corners[i][1]][1], bounds[corners[i][2]][2]};
				float[] cornerUv = baseUv[Math.floorMod(i - turns, 4)];
				vertices[i] = new float[] {corner[0], corner[1], corner[2], cornerUv[0] * su, cornerUv[1] * sv};
			}
			int tint = 0xFFFFFF;
			if (face.has("tintindex")) {
				int index = face.get("tintindex").getAsInt();
				tint = index >= 0 && index < tints.size() ? tints.get(index) : 0xFFFFFF;
			}
			out.add(Quad.of(elementPose, texture, tint, FACE_NORMALS.get(side), vertices));
		}
	}

	/** Default face UVs from vanilla FaceBakery. */
	private static float[] defaultUv(String side, Vector3f from, Vector3f to) {
		return switch (side) {
			case "down" -> new float[] {from.x, 16 - to.z, to.x, 16 - from.z};
			case "up" -> new float[] {from.x, from.z, to.x, to.z};
			case "north" -> new float[] {16 - to.x, 16 - to.y, 16 - from.x, 16 - from.y};
			case "south" -> new float[] {from.x, 16 - to.y, to.x, 16 - from.y};
			case "west" -> new float[] {from.z, 16 - to.y, to.z, 16 - from.y};
			default -> new float[] {16 - to.z, 16 - to.y, 16 - from.z, 16 - from.y};
		};
	}

	// ---- special (entity) models, ported from the vanilla model layer definitions ----

	private boolean special(JsonObject special, Matrix4f pose, List<Quad> out) {
		String type = stripNamespace(special.get("type").getAsString());
		switch (type) {
			case "chest" -> {
				String name = special.has("texture") ? stripNamespace(special.get("texture").getAsString()) : "normal";
				Texture texture = texture("entity/chest/" + name);
				if (texture == null) {
					return false;
				}
				Part root = new Part();
				root.child(0, 0, 0).box(0, 19, 1, 0, 1, 14, 10, 14, 0, false, 64, 64);
				root.child(0, 9, 1).box(0, 0, 1, 0, 0, 14, 5, 14, 0, false, 64, 64);
				root.child(0, 9, 1).box(0, 0, 7, -2, 14, 2, 4, 1, 0, false, 64, 64);
				root.emit(pose, texture, 0xFFFFFF, out);
				return true;
			}
			case "head" -> {
				return head(stripNamespace(special.get("kind").getAsString()), pose, out);
			}
			case "shield" -> {
				Texture texture = texture("entity/shield/shield_base_nopattern");
				if (texture == null) {
					return false;
				}
				Part root = new Part();
				root.child(0, 0, 0).box(0, 0, -6, -11, -2, 12, 22, 1, 0, false, 64, 64);
				root.child(0, 0, 0).box(26, 0, -1, -3, -1, 2, 6, 6, 0, false, 64, 64);
				root.emit(pose, texture, 0xFFFFFF, out);
				return true;
			}
			case "banner" -> {
				Texture base = texture("entity/banner/banner_base");
				Texture pattern = texture("entity/banner/base");
				if (base == null) {
					return false;
				}
				String colorName = special.has("color") ? special.get("color").getAsString() : "white";
				int color = DyeColor.byName(colorName, DyeColor.WHITE).getTextureDiffuseColor() & 0xFFFFFF;
				Part body = new Part();
				body.child(0, 0, 0).box(44, 0, -1, -42, -1, 2, 42, 2, 0, false, 64, 64);
				body.child(0, 0, 0).box(0, 42, -10, -44, -1, 20, 2, 2, 0, false, 64, 64);
				body.emit(pose, base, 0xFFFFFF, out);
				Part flag = new Part();
				Part cloth = flag.child(0, -44, 0);
				cloth.xRot = (-0.0125f + 0.01f) * (float) Math.PI;
				cloth.box(0, 0, -10, 0, -2, 20, 40, 1, 0, false, 64, 64);
				flag.emit(pose, base, 0xFFFFFF, out);
				if (pattern != null) {
					flag.emit(pose, pattern, color, out);
				}
				return true;
			}
			case "decorated_pot" -> {
				Texture base = texture("entity/decorated_pot/decorated_pot_base");
				Texture side = texture("entity/decorated_pot/decorated_pot_side");
				if (base == null || side == null) {
					return false;
				}
				float pi = (float) Math.PI;
				Part baseRoot = new Part();
				Part neck = baseRoot.child(0, 37, 16);
				neck.xRot = pi;
				neck.box(0, 0, 4, 17, 4, 8, 3, 8, -0.1f, false, 32, 32);
				neck.box(0, 5, 5, 20, 5, 6, 1, 6, 0.2f, false, 32, 32);
				baseRoot.child(1, 16, 1).box(-14, 13, 0, 0, 0, 14, 0, 14, 0, false, 32, 32);
				baseRoot.child(1, 0, 1).box(-14, 13, 0, 0, 0, 14, 0, 14, 0, false, 32, 32);
				baseRoot.emit(pose, base, 0xFFFFFF, out);
				Part sides = new Part();
				float[][] poses = {
					{15, 16, 1, 0, 0, pi},
					{1, 16, 1, 0, -pi / 2, pi},
					{15, 16, 15, 0, pi / 2, pi},
					{1, 16, 15, pi, 0, 0},
				};
				for (float[] p : poses) {
					Part plane = sides.child(p[0], p[1], p[2]);
					plane.xRot = p[3];
					plane.yRot = p[4];
					plane.zRot = p[5];
					plane.box(1, 0, 0, 0, 0, 14, 16, 0, 0, false, 16, 16).onlyNorth = true;
				}
				sides.emit(pose, side, 0xFFFFFF, out);
				return true;
			}
			default -> {
				return false;
			}
		}
	}

	private boolean head(String kind, Matrix4f pose, List<Quad> out) {
		if (kind.equals("dragon")) {
			Texture texture = texture("entity/enderdragon/dragon");
			if (texture == null) {
				return false;
			}
			Part root = new Part();
			Part head = root.child(0, -7.986666f * 0.75f, 0);
			head.xScale = head.yScale = head.zScale = 0.75f;
			head.box(176, 44, -6, -1, -24, 12, 5, 16, 0, false, 256, 256);
			head.box(112, 30, -8, -8, -10, 16, 16, 16, 0, false, 256, 256);
			head.box(0, 0, -5, -12, -4, 2, 4, 6, 0, true, 256, 256);
			head.box(112, 0, -5, -3, -22, 2, 2, 4, 0, true, 256, 256);
			head.box(0, 0, 3, -12, -4, 2, 4, 6, 0, false, 256, 256);
			head.box(112, 0, 3, -3, -22, 2, 2, 4, 0, false, 256, 256);
			Part jaw = head.child(0, 4, -8);
			jaw.xRot = 0.2f;
			jaw.box(176, 65, -6, 0, -16, 12, 4, 16, 0, false, 256, 256);
			root.emit(pose, texture, 0xFFFFFF, out);
			return true;
		}
		String path;
		int texHeight;
		boolean hat;
		switch (kind) {
			case "skeleton" -> { path = "entity/skeleton/skeleton"; texHeight = 32; hat = false; }
			case "wither_skeleton" -> { path = "entity/skeleton/wither_skeleton"; texHeight = 32; hat = false; }
			case "creeper" -> { path = "entity/creeper/creeper"; texHeight = 32; hat = false; }
			case "zombie" -> { path = "entity/zombie/zombie"; texHeight = 64; hat = true; }
			case "player" -> { path = "entity/player/wide/steve"; texHeight = 64; hat = true; }
			default -> {
				return false;
			}
		}
		Texture texture = texture(path);
		if (texture == null) {
			return false;
		}
		Part root = new Part();
		Part head = root.child(0, 0, 0);
		head.box(0, 0, -4, -8, -4, 8, 8, 8, 0, false, 64, texHeight);
		if (hat) {
			head.box(32, 0, -4, -8, -4, 8, 8, 8, 0.25f, false, 64, texHeight);
		}
		root.emit(pose, texture, 0xFFFFFF, out);
		return true;
	}

	/** A minimal port of vanilla ModelPart: pose (offset, ZYX rotation, scale), box-UV cubes and children. */
	private static final class Part {
		float x;
		float y;
		float z;
		float xRot;
		float yRot;
		float zRot;
		float xScale = 1;
		float yScale = 1;
		float zScale = 1;
		final List<Box> boxes = new ArrayList<>();
		final List<Part> children = new ArrayList<>();

		Part child(float x, float y, float z) {
			Part child = new Part();
			child.x = x;
			child.y = y;
			child.z = z;
			children.add(child);
			return child;
		}

		Box box(int u, int v, float x0, float y0, float z0, float w, float h, float d, float grow, boolean mirror, int texWidth, int texHeight) {
			Box box = new Box(u, v, x0, y0, z0, w, h, d, grow, mirror, texWidth, texHeight);
			boxes.add(box);
			return box;
		}

		void emit(Matrix4f parent, Texture texture, int tint, List<Quad> out) {
			Matrix4f pose = new Matrix4f(parent).translate(x / 16f, y / 16f, z / 16f);
			if (xRot != 0 || yRot != 0 || zRot != 0) {
				pose.rotate(new Quaternionf().rotationZYX(zRot, yRot, xRot));
			}
			pose.scale(xScale, yScale, zScale);
			for (Box box : boxes) {
				box.emit(pose, texture, tint, out);
			}
			for (Part child : children) {
				child.emit(pose, texture, tint, out);
			}
		}
	}

	/** Port of vanilla ModelPart.Cube polygon and UV layout. */
	private static final class Box {
		final int u;
		final int v;
		final float x0;
		final float y0;
		final float z0;
		final float w;
		final float h;
		final float d;
		final float grow;
		final boolean mirror;
		final int texWidth;
		final int texHeight;
		boolean onlyNorth;

		Box(int u, int v, float x0, float y0, float z0, float w, float h, float d, float grow, boolean mirror, int texWidth, int texHeight) {
			this.u = u;
			this.v = v;
			this.x0 = x0;
			this.y0 = y0;
			this.z0 = z0;
			this.w = w;
			this.h = h;
			this.d = d;
			this.grow = grow;
			this.mirror = mirror;
			this.texWidth = texWidth;
			this.texHeight = texHeight;
		}

		void emit(Matrix4f pose, Texture texture, int tint, List<Quad> out) {
			float minX = x0 - grow;
			float minY = y0 - grow;
			float minZ = z0 - grow;
			float maxX = x0 + w + grow;
			float maxY = y0 + h + grow;
			float maxZ = z0 + d + grow;
			if (mirror) {
				float tmp = maxX;
				maxX = minX;
				minX = tmp;
			}
			float[] t0 = {minX, minY, minZ};
			float[] t1 = {maxX, minY, minZ};
			float[] t2 = {maxX, maxY, minZ};
			float[] t3 = {minX, maxY, minZ};
			float[] l0 = {minX, minY, maxZ};
			float[] l1 = {maxX, minY, maxZ};
			float[] l2 = {maxX, maxY, maxZ};
			float[] l3 = {minX, maxY, maxZ};
			float u0 = u;
			float u1 = u + d;
			float u2 = u + d + w;
			float u22 = u + d + w + w;
			float u3 = u + d + w + d;
			float u4 = u + d + w + d + w;
			float v0 = v;
			float v1 = v + d;
			float v2 = v + d + h;
			Matrix4f scaled = new Matrix4f(pose).scale(1 / 16f);
			if (!onlyNorth) {
				polygon(scaled, texture, tint, new float[][] {l1, l0, t0, t1}, u1, v0, u2, v1, new Vector3f(0, -1, 0), out);
				polygon(scaled, texture, tint, new float[][] {t2, t3, l3, l2}, u2, v1, u22, v0, new Vector3f(0, 1, 0), out);
				polygon(scaled, texture, tint, new float[][] {t0, l0, l3, t3}, u0, v1, u1, v2, new Vector3f(mirror ? 1 : -1, 0, 0), out);
			}
			polygon(scaled, texture, tint, new float[][] {t1, t0, t3, t2}, u1, v1, u2, v2, new Vector3f(0, 0, -1), out);
			if (!onlyNorth) {
				polygon(scaled, texture, tint, new float[][] {l1, t1, t2, l2}, u2, v1, u3, v2, new Vector3f(mirror ? -1 : 1, 0, 0), out);
				polygon(scaled, texture, tint, new float[][] {l0, l1, l2, l3}, u3, v1, u4, v2, new Vector3f(0, 0, 1), out);
			}
		}

		private void polygon(Matrix4f pose, Texture texture, int tint, float[][] corners, float pu0, float pv0, float pu1, float pv1, Vector3f normal, List<Quad> out) {
			float su = texture.width / (float) texWidth;
			float sv = texture.height / (float) texHeight;
			float[][] uvs = {{pu1, pv0}, {pu0, pv0}, {pu0, pv1}, {pu1, pv1}};
			float[][] vertices = new float[4][];
			for (int i = 0; i < 4; i++) {
				vertices[i] = new float[] {corners[i][0], corners[i][1], corners[i][2], uvs[i][0] * su, uvs[i][1] * sv};
			}
			out.add(Quad.of(pose, texture, tint, normal, vertices));
		}
	}

	// ---- rasterizer ----

	/** A textured quad in GUI space: x right, y up, z towards the viewer, in units of the 16px slot. */
	private record Quad(float[][] vertices, Texture texture, int tint, Vector3f normal) {
		static Quad of(Matrix4f pose, Texture texture, int tint, Vector3f normal, float[][] local) {
			float[][] vertices = new float[4][];
			Vector3f p = new Vector3f();
			for (int i = 0; i < 4; i++) {
				pose.transformPosition(local[i][0], local[i][1], local[i][2], p);
				vertices[i] = new float[] {p.x, p.y, p.z, local[i][3], local[i][4]};
			}
			Vector3f n = pose.normal(new Matrix3f()).transform(new Vector3f(normal));
			if (n.lengthSquared() > 0) {
				n.normalize();
			}
			return new Quad(vertices, texture, tint, n);
		}

		float depth() {
			return (vertices[0][2] + vertices[1][2] + vertices[2][2] + vertices[3][2]) / 4;
		}
	}

	private static final class Canvas {
		final float[] r = new float[SIZE * SIZE];
		final float[] g = new float[SIZE * SIZE];
		final float[] b = new float[SIZE * SIZE];
		final float[] a = new float[SIZE * SIZE];
		final float[] depth = new float[SIZE * SIZE];

		Canvas() {
			java.util.Arrays.fill(depth, Float.NEGATIVE_INFINITY);
		}

		void draw(List<Quad> quads, Vector3f[] lights) {
			List<Quad> visible = new ArrayList<>();
			for (Quad quad : quads) {
				// Back faces point away from the viewer (vanilla culls them for items).
				if (quad.normal().z >= -1e-4f) {
					visible.add(quad);
				}
			}
			for (Quad quad : visible) {
				rasterize(quad, lights, true);
			}
			visible.sort(Comparator.comparingDouble(Quad::depth));
			for (Quad quad : visible) {
				rasterize(quad, lights, false);
			}
		}

		/** Opaque pass writes depth for fully opaque texels; translucent pass blends the rest back to front. */
		private void rasterize(Quad quad, Vector3f[] lights, boolean opaquePass) {
			float light = light(quad.normal(), lights);
			float tr = ((quad.tint() >> 16) & 0xFF) / 255f * light;
			float tg = ((quad.tint() >> 8) & 0xFF) / 255f * light;
			float tb = (quad.tint() & 0xFF) / 255f * light;
			float[][] v = quad.vertices();
			float minU = Float.MAX_VALUE;
			float maxU = -Float.MAX_VALUE;
			float minV = Float.MAX_VALUE;
			float maxV = -Float.MAX_VALUE;
			for (float[] vertex : v) {
				minU = Math.min(minU, vertex[3]);
				maxU = Math.max(maxU, vertex[3]);
				minV = Math.min(minV, vertex[4]);
				maxV = Math.max(maxV, vertex[4]);
			}
			float[] uvClamp = {minU, maxU, minV, maxV};
			triangle(v[0], v[1], v[2], quad.texture(), tr, tg, tb, uvClamp, opaquePass);
			triangle(v[0], v[2], v[3], quad.texture(), tr, tg, tb, uvClamp, opaquePass);
		}

		private void triangle(float[] p0, float[] p1, float[] p2, Texture texture, float tr, float tg, float tb, float[] uvClamp, boolean opaquePass) {
			float x0 = SIZE / 2f + p0[0] * SIZE;
			float y0 = SIZE / 2f - p0[1] * SIZE;
			float x1 = SIZE / 2f + p1[0] * SIZE;
			float y1 = SIZE / 2f - p1[1] * SIZE;
			float x2 = SIZE / 2f + p2[0] * SIZE;
			float y2 = SIZE / 2f - p2[1] * SIZE;
			float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
			if (Math.abs(area) < 1e-6f) {
				return;
			}
			int minX = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2))));
			int maxX = Math.min(SIZE - 1, (int) Math.ceil(Math.max(x0, Math.max(x1, x2))));
			int minY = Math.max(0, (int) Math.floor(Math.min(y0, Math.min(y1, y2))));
			int maxY = Math.min(SIZE - 1, (int) Math.ceil(Math.max(y0, Math.max(y1, y2))));
			float eps = 1e-4f;
			for (int py = minY; py <= maxY; py++) {
				for (int px = minX; px <= maxX; px++) {
					float sx = px + 0.5f;
					float sy = py + 0.5f;
					float w0 = ((x1 - sx) * (y2 - sy) - (x2 - sx) * (y1 - sy)) / area;
					float w1 = ((x2 - sx) * (y0 - sy) - (x0 - sx) * (y2 - sy)) / area;
					float w2 = 1 - w0 - w1;
					if (w0 < -eps || w1 < -eps || w2 < -eps) {
						continue;
					}
					float z = w0 * p0[2] + w1 * p1[2] + w2 * p2[2];
					int index = py * SIZE + px;
					if (z < depth[index] - 1e-4f) {
						continue;
					}
					float u = clampUv(w0 * p0[3] + w1 * p1[3] + w2 * p2[3], uvClamp[0], uvClamp[1]);
					float v = clampUv(w0 * p0[4] + w1 * p1[4] + w2 * p2[4], uvClamp[2], uvClamp[3]);
					int texel = texture.sample(u, v);
					float alpha = ((texel >>> 24) & 0xFF) / 255f;
					if (alpha < CUTOUT) {
						continue;
					}
					boolean opaque = alpha >= 0.99f;
					if (opaque != opaquePass) {
						continue;
					}
					float sr = ((texel >> 16) & 0xFF) / 255f * tr;
					float sg = ((texel >> 8) & 0xFF) / 255f * tg;
					float sb = (texel & 0xFF) / 255f * tb;
					if (opaque) {
						r[index] = sr;
						g[index] = sg;
						b[index] = sb;
						a[index] = 1;
						depth[index] = z;
					} else {
						r[index] = sr * alpha + r[index] * (1 - alpha);
						g[index] = sg * alpha + g[index] * (1 - alpha);
						b[index] = sb * alpha + b[index] * (1 - alpha);
						a[index] = alpha + a[index] * (1 - alpha);
					}
				}
			}
		}

		private static float clampUv(float value, float min, float max) {
			float inset = 1e-3f;
			return Math.max(min + inset, Math.min(max - inset, value));
		}

		boolean isEmpty() {
			for (float alpha : a) {
				if (alpha > 0) {
					return false;
				}
			}
			return true;
		}

		byte[] toPng() throws IOException {
			BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
			for (int i = 0; i < SIZE * SIZE; i++) {
				float alpha = a[i];
				if (alpha <= 0) {
					continue;
				}
				// Colors are premultiplied by the blend, so divide out the accumulated alpha.
				int ir = channel(r[i] / alpha);
				int ig = channel(g[i] / alpha);
				int ib = channel(b[i] / alpha);
				image.setRGB(i % SIZE, i / SIZE, (channel(alpha) << 24) | (ir << 16) | (ig << 8) | ib);
			}
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(image, "png", out);
			return out.toByteArray();
		}

		private static int channel(float value) {
			return Math.max(0, Math.min(255, Math.round(value * 255)));
		}
	}

	private static float light(Vector3f normal, Vector3f[] lights) {
		// The GUI draws items with a Y flip, so normals are lit in that space.
		Vector3f n = new Vector3f(normal.x, -normal.y, normal.z);
		float l0 = Math.max(0, lights[0].dot(n));
		float l1 = Math.max(0, lights[1].dot(n));
		return Math.min(1, (l0 + l1) * 0.6f + 0.4f);
	}

	private static Vector3f[] lights(Matrix4f pose) {
		return new Vector3f[] {pose.transformDirection(new Vector3f(LIGHT_0)), pose.transformDirection(new Vector3f(LIGHT_1))};
	}

	// ---- textures and files ----

	private static final class Texture {
		final int width;
		final int height;
		final int[] argb;

		Texture(int width, int height, int[] argb) {
			this.width = width;
			this.height = height;
			this.argb = argb;
		}

		int sample(float u, float v) {
			int x = Math.max(0, Math.min(width - 1, (int) Math.floor(u)));
			int y = Math.max(0, Math.min(height - 1, (int) Math.floor(v)));
			return argb[y * width + x];
		}
	}

	private @Nullable Texture texture(String path) {
		if (textureCache.containsKey(path)) {
			return textureCache.get(path);
		}
		Texture texture = null;
		byte[] png = assets.read("assets/minecraft/textures/" + path + ".png");
		if (png != null) {
			try {
				BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
				if (image != null) {
					int width = image.getWidth();
					// Animated textures are vertical strips of square frames; use the first frame.
					boolean animated = assets.read("assets/minecraft/textures/" + path + ".png.mcmeta") != null && image.getHeight() > width;
					int height = animated ? width : image.getHeight();
					texture = new Texture(width, height, image.getRGB(0, 0, width, height, null, 0, width));
				}
			} catch (IOException e) {
				texture = null;
			}
		}
		textureCache.put(path, texture);
		return texture;
	}

	private @Nullable String resolveTexture(Map<String, String> textures, String key) {
		String value = key.startsWith("#") ? key : "#" + key;
		for (int depth = 0; depth < 10 && value != null && value.startsWith("#"); depth++) {
			value = textures.get(value.substring(1));
		}
		return value == null ? null : stripNamespace(value);
	}

	private @Nullable JsonObject json(String entryName) {
		byte[] bytes = assets.read(entryName);
		if (bytes == null) {
			return null;
		}
		try {
			return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static Vector3f vec(@Nullable JsonElement element, float fallback) {
		if (element == null) {
			return new Vector3f(fallback);
		}
		if (element.isJsonPrimitive()) {
			return new Vector3f(element.getAsFloat());
		}
		JsonArray array = element.getAsJsonArray();
		return new Vector3f(array.get(0).getAsFloat(), array.get(1).getAsFloat(), array.get(2).getAsFloat());
	}

	private static float[] floats(JsonArray array) {
		float[] out = new float[array.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = array.get(i).getAsFloat();
		}
		return out;
	}

	private static float clamp(float value, float limit) {
		return Math.max(-limit, Math.min(limit, value));
	}

	static String stripNamespace(String id) {
		int colon = id.indexOf(':');
		return colon < 0 ? id : id.substring(colon + 1);
	}
}
