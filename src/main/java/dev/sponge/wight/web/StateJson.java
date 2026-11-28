package dev.sponge.wight.web;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.sponge.wight.config.WightConfig.TeamConfig;
import dev.sponge.wight.race.Catalog;
import dev.sponge.wight.race.RaceManager;
import dev.sponge.wight.race.RaceState.Earned;
import dev.sponge.wight.race.RaceState.TeamProgress;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerPlayer;

/**
 * Serializes the race as seen by one team. Built on the server thread.
 * The viewer's own team gets full criterion detail; other teams only show which advancements are done.
 */
public final class StateJson {
	private static final Gson GSON = new Gson();

	private StateJson() {
	}

	public static String build(RaceManager race, TextureSource textures, String viewerTeamId) {
		JsonObject root = new JsonObject();
		root.addProperty("version", race.version());
		root.addProperty("viewer", viewerTeamId);
		root.addProperty("now", System.currentTimeMillis());
		if (race.state().startedAt != null) {
			root.addProperty("startedAt", race.state().startedAt);
		}
		root.addProperty("total", race.catalog().total());
		root.addProperty("texturesReady", textures != null && textures.isReady());

		Set<String> iconItems = new LinkedHashSet<>();
		JsonArray categories = new JsonArray();
		for (Catalog.Category category : race.catalog().categories()) {
			JsonObject cat = new JsonObject();
			cat.addProperty("id", category.id());
			cat.addProperty("title", category.title());
			cat.addProperty("icon", category.icon());
			iconItems.add(category.icon());
			JsonArray advancements = new JsonArray();
			for (Catalog.Entry entry : category.entries()) {
				advancements.add(entry(entry));
				iconItems.add(entry.iconItem());
			}
			cat.add("advancements", advancements);
			categories.add(cat);
		}
		root.add("categories", categories);

		JsonArray teams = new JsonArray();
		for (TeamConfig team : race.config().teams) {
			teams.add(team(race, team, team.id.equals(viewerTeamId)));
		}
		root.add("teams", teams);

		JsonObject icons = new JsonObject();
		if (textures != null) {
			for (String item : iconItems) {
				JsonObject icon = textures.icon(item);
				if (icon != null) {
					icons.add(item, icon);
				}
			}
		}
		root.add("icons", icons);
		return GSON.toJson(root);
	}

	private static JsonObject entry(Catalog.Entry entry) {
		JsonObject adv = new JsonObject();
		adv.addProperty("id", entry.id());
		adv.addProperty("title", entry.title());
		adv.addProperty("description", entry.description());
		adv.addProperty("frame", entry.frame());
		adv.addProperty("icon", entry.iconItem());
		adv.addProperty("x", entry.x());
		adv.addProperty("y", entry.y());
		if (entry.parent() != null) {
			adv.addProperty("parent", entry.parent());
		}
		JsonArray groups = new JsonArray();
		for (String criterion : entry.groups()) {
			JsonArray pair = new JsonArray();
			pair.add(criterion);
			pair.add(Catalog.criterionLabel(criterion));
			groups.add(pair);
		}
		adv.add("criteria", groups);
		return adv;
	}

	/** Public team list for the login screen. */
	public static String teams(RaceManager race) {
		JsonArray teams = new JsonArray();
		for (TeamConfig team : race.config().teams) {
			JsonObject out = new JsonObject();
			out.addProperty("id", team.id);
			out.addProperty("name", team.name);
			out.addProperty("color", String.format("#%06x", RaceManager.teamRgb(team)));
			teams.add(out);
		}
		return GSON.toJson(teams);
	}

	private static JsonObject team(RaceManager race, TeamConfig team, boolean own) {
		TeamProgress progress = race.progress(team.id);
		JsonObject out = new JsonObject();
		out.addProperty("id", team.id);
		out.addProperty("name", team.name);
		out.addProperty("color", String.format("#%06x", RaceManager.teamRgb(team)));
		if (progress.finishedAt != null) {
			out.addProperty("finishedAt", progress.finishedAt);
		}

		JsonArray members = new JsonArray();
		for (String name : team.players) {
			JsonObject member = new JsonObject();
			ServerPlayer online = race.server().getPlayerList().getPlayerByName(name);
			member.addProperty("name", online == null ? name : online.getName().getString());
			member.addProperty("online", online != null);
			if (online != null) {
				member.addProperty("uuid", online.getUUID().toString());
			}
			members.add(member);
		}
		out.add("members", members);

		int done = 0;
		JsonObject advancements = new JsonObject();
		for (Catalog.Entry entry : race.catalog().entries()) {
			Map<String, Earned> earned = progress.earnedFor(entry.id());
			if (earned.isEmpty()) {
				continue;
			}
			boolean isDone = entry.isDone(earned::containsKey);
			if (!own && !isDone) {
				continue;
			}
			JsonObject adv = new JsonObject();
			adv.addProperty("done", isDone);
			if (isDone) {
				done++;
				// The criterion that completed it is the most recent one.
				Earned last = earned.values().stream().max((a, b) -> Long.compare(a.at(), b.at())).orElseThrow();
				adv.addProperty("by", last.by());
				adv.addProperty("at", last.at());
			}
			advancements.add(entry.id(), adv);
			if (!own) {
				continue;
			}
			adv.addProperty("count", entry.count(earned::containsKey));
			JsonObject criteria = new JsonObject();
			for (Map.Entry<String, Earned> e : earned.entrySet()) {
				JsonObject c = new JsonObject();
				c.addProperty("by", e.getValue().by());
				c.addProperty("at", e.getValue().at());
				criteria.add(e.getKey(), c);
			}
			adv.add("got", criteria);
		}
		out.addProperty("done", done);
		out.add("advancements", advancements);
		return out;
	}
}
