package dev.sponge.wight.gui;

import dev.sponge.wight.config.WightConfig.TeamConfig;
import dev.sponge.wight.race.Catalog;
import dev.sponge.wight.race.RaceManager;
import dev.sponge.wight.race.RaceState.Earned;
import dev.sponge.wight.race.RaceState.TeamProgress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.scores.TeamColor;

/**
 * Read-only six row chest showing a team's advancements.
 *
 * Row 1: category tabs and the team switch. Rows 2-5: advancements. Row 6: paging and summary.
 */
public class ProgressMenu extends ChestMenu {
	private static final int ROWS = 6;
	private static final int TAB_SLOTS = 7;
	private static final int TEAM_SLOT = 8;
	private static final int CONTENT_START = 9;
	private static final int CONTENT_SIZE = 36;
	private static final int PREV_SLOT = 45;
	private static final int SUMMARY_SLOT = 49;
	private static final int NEXT_SLOT = 53;
	private static final int MAX_MISSING_LINES = 10;

	private final RaceManager race;
	private final SimpleContainer container;
	private int teamIndex;
	private int category;
	private int page;
	private long renderedVersion = -1;

	private ProgressMenu(int containerId, Inventory inventory, SimpleContainer container, RaceManager race, int teamIndex) {
		super(MenuType.GENERIC_9x6, containerId, inventory, container, ROWS);
		this.race = race;
		this.container = container;
		this.teamIndex = teamIndex;
		render();
	}

	public static void open(ServerPlayer player, RaceManager race) {
		List<TeamConfig> teams = race.config().teams;
		int teamIndex = race.teamOf(player).map(teams::indexOf).orElse(0);
		player.openMenu(new SimpleMenuProvider(
			(id, inventory, p) -> new ProgressMenu(id, inventory, new SimpleContainer(ROWS * 9), race, teamIndex),
			Component.literal("Advancement Race")
		));
	}

	// ---- interaction: the menu is read-only, clicks only navigate ----

	@Override
	public void clicked(int slotIndex, int buttonNum, ContainerInput input, Player player) {
		if (input == ContainerInput.PICKUP && slotIndex >= 0 && slotIndex < ROWS * 9) {
			handleClick(slotIndex);
		}
		sendAllDataToRemote();
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		return ItemStack.EMPTY;
	}

	@Override
	public boolean stillValid(Player player) {
		return true;
	}

	private void handleClick(int slot) {
		List<Catalog.Category> categories = race.catalog().categories();
		if (slot < TAB_SLOTS && slot < categories.size()) {
			category = slot;
			page = 0;
		} else if (slot == TEAM_SLOT) {
			teamIndex = (teamIndex + 1) % race.config().teams.size();
		} else if (slot == PREV_SLOT && page > 0) {
			page--;
		} else if (slot == NEXT_SLOT && page < pageCount() - 1) {
			page++;
		} else {
			return;
		}
		render();
	}

	// ---- rendering ----

	private TeamConfig team() {
		List<TeamConfig> teams = race.config().teams;
		teamIndex = Math.floorMod(teamIndex, teams.size());
		return teams.get(teamIndex);
	}

	private List<Catalog.Entry> entries() {
		List<Catalog.Category> categories = race.catalog().categories();
		if (categories.isEmpty()) {
			return List.of();
		}
		category = Math.min(category, categories.size() - 1);
		return categories.get(category).entries();
	}

	private int pageCount() {
		return Math.max(1, (entries().size() + CONTENT_SIZE - 1) / CONTENT_SIZE);
	}

	/** Called every so often so open menus follow live progress. */
	public void refreshIfChanged() {
		if (race.version() != renderedVersion) {
			render();
		}
	}

	private void render() {
		renderedVersion = race.version();
		container.clearContent();
		TeamConfig team = team();
		TeamProgress progress = race.progress(team.id);
		List<Catalog.Category> categories = race.catalog().categories();

		for (int i = 0; i < 9; i++) {
			container.setItem(i, filler());
			container.setItem(45 + i, filler());
		}
		for (int i = 0; i < Math.min(TAB_SLOTS, categories.size()); i++) {
			container.setItem(i, tab(categories.get(i), i == category, progress));
		}
		container.setItem(TEAM_SLOT, teamSwitch(team));

		List<Catalog.Entry> entries = entries();
		page = Math.min(page, pageCount() - 1);
		for (int i = 0; i < CONTENT_SIZE; i++) {
			int index = page * CONTENT_SIZE + i;
			if (index < entries.size()) {
				container.setItem(CONTENT_START + i, advancement(entries.get(index), team, progress));
			}
		}

		if (page > 0) {
			container.setItem(PREV_SLOT, button(Items.ARROW, "Previous page"));
		}
		if (page < pageCount() - 1) {
			container.setItem(NEXT_SLOT, button(Items.ARROW, "Next page"));
		}
		container.setItem(SUMMARY_SLOT, summary());
		broadcastChanges();
	}

	private ItemStack advancement(Catalog.Entry entry, TeamConfig team, TeamProgress progress) {
		Map<String, Earned> earned = progress.earnedFor(entry.id());
		boolean done = entry.isDone(earned::containsKey);
		ItemStack stack = entry.icon().create();
		ChatFormatting titleColor = done ? ChatFormatting.GREEN : entry.frame().equals("challenge") ? ChatFormatting.DARK_PURPLE : ChatFormatting.WHITE;
		stack.set(DataComponents.CUSTOM_NAME, plain(entry.title(), titleColor));

		List<Component> lore = new ArrayList<>();
		lore.add(plain(entry.description(), ChatFormatting.GRAY));
		lore.add(Component.empty());
		if (done) {
			Earned last = earned.values().stream().max((a, b) -> Long.compare(a.at(), b.at())).orElseThrow();
			lore.add(plain("Done by " + last.by(), ChatFormatting.GREEN));
		} else {
			lore.add(plain("Not done", ChatFormatting.RED));
		}
		if (entry.isProgressive()) {
			lore.add(plain("Progress: " + entry.count(earned::containsKey) + "/" + entry.total(), ChatFormatting.YELLOW));
			if (!done) {
				List<String> missing = entry.missing(earned::containsKey);
				lore.add(plain("Missing:", ChatFormatting.GRAY));
				for (int i = 0; i < Math.min(MAX_MISSING_LINES, missing.size()); i++) {
					lore.add(plain(" - " + Catalog.criterionLabel(missing.get(i)), ChatFormatting.DARK_GRAY));
				}
				if (missing.size() > MAX_MISSING_LINES) {
					lore.add(plain(" ...and " + (missing.size() - MAX_MISSING_LINES) + " more", ChatFormatting.DARK_GRAY));
				}
			}
		}
		lore.add(Component.empty());
		for (TeamConfig other : race.config().teams) {
			if (other == team) {
				continue;
			}
			Map<String, Earned> otherEarned = race.progress(other.id).earnedFor(entry.id());
			String status = entry.isDone(otherEarned::containsKey) ? "done"
				: entry.isProgressive() ? entry.count(otherEarned::containsKey) + "/" + entry.total() : "not done";
			lore.add(plain(other.name + ": " + status, RaceManager.teamColor(other)));
		}
		stack.set(DataComponents.LORE, new ItemLore(lore));
		stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, done);
		return hideExtras(stack);
	}

	private ItemStack tab(Catalog.Category category, boolean selected, TeamProgress progress) {
		ItemStack stack = race.catalog().get(category.entries().getFirst().id()).icon().create();
		long done = category.entries().stream().filter(e -> e.isDone(c -> progress.has(e.id(), c))).count();
		stack.set(DataComponents.CUSTOM_NAME, plain(category.title(), selected ? ChatFormatting.GOLD : ChatFormatting.WHITE));
		stack.set(DataComponents.LORE, new ItemLore(List.of(
			plain(done + "/" + category.entries().size() + " done", ChatFormatting.GRAY),
			plain(selected ? "Selected" : "Click to view", ChatFormatting.DARK_GRAY)
		)));
		stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, selected);
		return hideExtras(stack);
	}

	private ItemStack teamSwitch(TeamConfig team) {
		ItemStack stack = new ItemStack(wool(team));
		stack.set(DataComponents.CUSTOM_NAME, plain("Viewing: " + team.name, RaceManager.teamColor(team)));
		List<Component> lore = new ArrayList<>();
		lore.add(plain(race.doneCount(team.id) + "/" + race.catalog().total() + " advancements", ChatFormatting.GRAY));
		for (String member : team.players) {
			boolean online = race.isOnline(member);
			lore.add(plain((online ? "* " : "  ") + member, online ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY));
		}
		if (race.config().teams.size() > 1) {
			lore.add(plain("Click to switch team", ChatFormatting.DARK_GRAY));
		}
		stack.set(DataComponents.LORE, new ItemLore(lore));
		return stack;
	}

	private ItemStack summary() {
		ItemStack stack = new ItemStack(Items.WRITABLE_BOOK);
		stack.set(DataComponents.CUSTOM_NAME, plain("Race standings", ChatFormatting.GOLD));
		List<Component> lore = new ArrayList<>();
		int total = race.catalog().total();
		for (TeamConfig team : race.config().teams) {
			int done = race.doneCount(team.id);
			int percent = total == 0 ? 0 : done * 100 / total;
			MutableComponent line = plain(team.name + ": " + done + "/" + total + " (" + percent + "%)", RaceManager.teamColor(team));
			Long finishedIn = race.state().finishTime(race.progress(team.id));
			if (finishedIn != null) {
				line.append(plain(" finished " + RaceManager.formatDuration(finishedIn), ChatFormatting.GOLD));
			}
			lore.add(line);
		}
		Long elapsed = race.elapsed();
		if (elapsed != null) {
			String paused = race.state().isPaused() ? " (paused)" : "";
			lore.add(plain("Time: " + RaceManager.formatDuration(elapsed) + paused, ChatFormatting.GRAY));
		}
		stack.set(DataComponents.LORE, new ItemLore(lore));
		return stack;
	}

	private static ItemStack button(Item item, String name) {
		ItemStack stack = new ItemStack(item);
		stack.set(DataComponents.CUSTOM_NAME, plain(name, ChatFormatting.YELLOW));
		return stack;
	}

	private static ItemStack filler() {
		ItemStack stack = new ItemStack(Items.STAINED_GLASS_PANE.black());
		stack.set(DataComponents.TOOLTIP_DISPLAY, new TooltipDisplay(true, new java.util.LinkedHashSet<>()));
		return stack;
	}

	/** Hide attribute/enchantment lines that some advancement icons (tools, armor) would show. */
	private static ItemStack hideExtras(ItemStack stack) {
		TooltipDisplay display = TooltipDisplay.DEFAULT
			.withHidden(DataComponents.ATTRIBUTE_MODIFIERS, true)
			.withHidden(DataComponents.ENCHANTMENTS, true)
			.withHidden(DataComponents.STORED_ENCHANTMENTS, true)
			.withHidden(DataComponents.POTION_CONTENTS, true);
		stack.set(DataComponents.TOOLTIP_DISPLAY, display);
		return stack;
	}

	private static Item wool(TeamConfig team) {
		return switch (RaceManager.teamColor(team)) {
			case RED, DARK_RED -> Items.WOOL.red();
			case BLUE, DARK_BLUE -> Items.WOOL.blue();
			case GREEN -> Items.WOOL.lime();
			case DARK_GREEN -> Items.WOOL.green();
			case AQUA -> Items.WOOL.lightBlue();
			case DARK_AQUA -> Items.WOOL.cyan();
			case GOLD -> Items.WOOL.orange();
			case YELLOW -> Items.WOOL.yellow();
			case LIGHT_PURPLE -> Items.WOOL.magenta();
			case DARK_PURPLE -> Items.WOOL.purple();
			case BLACK -> Items.WOOL.black();
			case DARK_GRAY -> Items.WOOL.gray();
			case GRAY -> Items.WOOL.lightGray();
			default -> Items.WOOL.white();
		};
	}

	private static MutableComponent plain(String text, ChatFormatting color) {
		return Component.literal(text).withStyle(style -> style.withItalic(false).withColor(color));
	}

	private static MutableComponent plain(String text, TeamColor color) {
		return Component.literal(text).withStyle(style -> style.withItalic(false).withColor(color.textColor()));
	}
}
