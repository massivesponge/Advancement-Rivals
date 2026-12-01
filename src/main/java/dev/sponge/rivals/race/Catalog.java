package dev.sponge.rivals.race;

import dev.sponge.rivals.config.RivalsConfig;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementNode;
import net.minecraft.advancements.AdvancementRequirements;
import net.minecraft.advancements.AdvancementTree;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStackTemplate;
import org.jspecify.annotations.Nullable;

/** The set of advancements that count towards 100%, grouped by tab, in tree order. */
public class Catalog {
	private static final List<String> TAB_ORDER = List.of(
		"minecraft:story/root", "minecraft:nether/root", "minecraft:end/root", "minecraft:adventure/root", "minecraft:husbandry/root"
	);

	public record Category(String id, String title, String icon, List<Entry> entries) {
	}

	public record Entry(
		String id,
		AdvancementHolder holder,
		String category,
		String title,
		String description,
		String frame,
		ItemStackTemplate icon,
		String iconItem,
		float x,
		float y,
		@Nullable String parent,
		AdvancementRequirements requirements
	) {
		public boolean isProgressive() {
			return requirements.size() > 1;
		}

		public int total() {
			return requirements.size();
		}

		/** Number of requirement groups satisfied by the given set of criteria. */
		public int count(Predicate<String> hasCriterion) {
			return requirements.count(hasCriterion);
		}

		public boolean isDone(Predicate<String> hasCriterion) {
			return requirements.test(hasCriterion);
		}

		/** One representative criterion name per requirement group (AND of ORs). */
		public List<String> groups() {
			return requirements.requirements().stream().map(group -> group.getFirst()).toList();
		}

		public List<String> missing(Predicate<String> hasCriterion) {
			List<String> missing = new ArrayList<>();
			for (List<String> group : requirements.requirements()) {
				if (group.stream().noneMatch(hasCriterion)) {
					missing.add(group.getFirst());
				}
			}
			return missing;
		}
	}

	private final List<Category> categories;
	private final Map<String, Entry> byId;

	private Catalog(List<Category> categories) {
		this.categories = categories;
		this.byId = new LinkedHashMap<>();
		for (Category category : categories) {
			for (Entry entry : category.entries()) {
				byId.put(entry.id(), entry);
			}
		}
	}

	public static Catalog build(AdvancementTree tree, RivalsConfig config) {
		List<AdvancementNode> roots = new ArrayList<>();
		tree.roots().forEach(roots::add);
		roots.sort(Comparator.comparingInt((AdvancementNode n) -> tabRank(n.holder().id().toString()))
			.thenComparing(n -> n.holder().id().toString()));

		List<Category> categories = new ArrayList<>();
		for (AdvancementNode root : roots) {
			if (!isShared(root.holder(), config) || root.advancement().display().isEmpty()) {
				continue;
			}
			List<Entry> entries = new ArrayList<>();
			String categoryId = root.holder().id().toString();
			collect(root, categoryId, config, entries);
			if (!entries.isEmpty()) {
				DisplayInfo display = root.advancement().display().get();
				categories.add(new Category(categoryId, display.title().getString(), itemId(display.icon()), entries));
			}
		}
		return new Catalog(categories);
	}

	private static void collect(AdvancementNode node, String category, RivalsConfig config, List<Entry> out) {
		AdvancementHolder holder = node.holder();
		if (isTracked(holder, config)) {
			DisplayInfo display = holder.value().display().orElseThrow();
			AdvancementNode parent = node.parent();
			out.add(new Entry(
				holder.id().toString(),
				holder,
				category,
				display.title().getString(),
				display.description().getString(),
				display.type().getSerializedName(),
				display.icon(),
				itemId(display.icon()),
				node.x(),
				node.y(),
				parent == null ? null : parent.holder().id().toString(),
				holder.value().requirements()
			));
		}
		List<AdvancementNode> children = new ArrayList<>();
		node.children().forEach(children::add);
		children.sort(Comparator.comparing(child -> child.holder().id().toString()));
		for (AdvancementNode child : children) {
			collect(child, category, config, out);
		}
	}

	private static int tabRank(String id) {
		int index = TAB_ORDER.indexOf(id);
		return index < 0 ? TAB_ORDER.size() : index;
	}

	private static String itemId(ItemStackTemplate icon) {
		return BuiltInRegistries.ITEM.getKey(icon.item().value()).toString();
	}

	/** Advancements whose criteria are shared between teammates. */
	public static boolean isShared(AdvancementHolder holder, RivalsConfig config) {
		Identifier id = holder.id();
		return config.tracksNamespace(id.getNamespace()) && !id.getPath().startsWith("recipes/") && !config.isExcluded(id.toString());
	}

	/** Shared advancements that also count towards 100%. */
	public static boolean isTracked(AdvancementHolder holder, RivalsConfig config) {
		return isShared(holder, config) && holder.value().display().isPresent() && !holder.value().requirements().isEmpty();
	}

	public List<Category> categories() {
		return categories;
	}

	public Collection<Entry> entries() {
		return byId.values();
	}

	public @Nullable Entry get(String id) {
		return byId.get(id);
	}

	public int total() {
		return byId.size();
	}

	/** Human readable name for a criterion, e.g. "minecraft:badlands" -> "Badlands". */
	public static String criterionLabel(String criterion) {
		Language language = Language.getInstance();
		String key = criterion.contains(":") ? criterion.replace(':', '.') : "minecraft." + criterion;
		for (String prefix : List.of("biome.", "entity.", "item.", "block.", "effect.")) {
			if (language.has(prefix + key)) {
				return language.getOrDefault(prefix + key);
			}
		}
		String path = criterion.substring(criterion.indexOf(':') + 1);
		path = path.substring(path.lastIndexOf('/') + 1);
		StringBuilder label = new StringBuilder();
		for (String word : path.split("_")) {
			if (word.isEmpty()) {
				continue;
			}
			if (!label.isEmpty()) {
				label.append(' ');
			}
			label.append(word.substring(0, 1).toUpperCase(Locale.ROOT)).append(word.substring(1));
		}
		return label.toString();
	}
}
