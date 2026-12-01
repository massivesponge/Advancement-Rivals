package dev.sponge.rivals.web;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.sponge.rivals.config.RivalsConfig;
import dev.sponge.rivals.config.RivalsConfig.TeamConfig;
import dev.sponge.rivals.config.RivalsConfig.Visibility;
import dev.sponge.rivals.race.Catalog;
import dev.sponge.rivals.race.RaceManager;
import dev.sponge.rivals.race.RaceState.Earned;
import dev.sponge.rivals.race.RaceState.TeamProgress;
import dev.sponge.rivals.race.Viewer;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;

/**
 * Serializes the race as seen by one viewer (a team, spectators or organizers). Built on the
 * server thread. Each team is included only as far as the privacy settings let the viewer see it.
 */
public final class StateJson {
	private static final Gson GSON = new Gson();

	private StateJson() {
	}

	public static String build(RaceManager race, TextureSource textures, Viewer viewer) {
		JsonObject root = new JsonObject();
		root.addProperty("version", race.version());
		root.addProperty("title", race.config().web.title);
		root.addProperty("viewer", viewer.key());
		long now = System.currentTimeMillis();
		root.addProperty("now", now);
		Long elapsed = race.state().elapsed(now);
		if (elapsed != null) {
			// Race time at "now" with pauses excluded; the page keeps counting from it unless paused.
			root.addProperty("elapsed", elapsed);
			root.addProperty("paused", race.state().isPaused());
		}
		root.addProperty("total", race.catalog().total());
		root.addProperty("texturesReady", textures != null && textures.isReady());

		JsonArray categories = new JsonArray();
		for (Catalog.Category category : race.catalog().categories()) {
			JsonObject cat = new JsonObject();
			cat.addProperty("id", category.id());
			cat.addProperty("title", category.title());
			cat.addProperty("icon", category.icon());
			JsonArray advancements = new JsonArray();
			for (Catalog.Entry entry : category.entries()) {
				advancements.add(entry(entry));
			}
			cat.add("advancements", advancements);
			categories.add(cat);
		}
		root.add("categories", categories);

		JsonArray teams = new JsonArray();
		for (TeamConfig team : race.config().teams) {
			teams.add(team(race, team, race.visibility(viewer, team)));
		}
		root.add("teams", teams);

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

	/** Public info for the login screen: title, teams and which other logins exist. */
	public static String login(RaceManager race) {
		RivalsConfig config = race.config();
		JsonObject root = new JsonObject();
		root.addProperty("title", config.web.title);
		root.addProperty("spectate", config.privacy.spectators != Visibility.HIDDEN);
		root.addProperty("organizer", config.web.hasOrganizerLogin());
		JsonArray teams = new JsonArray();
		for (TeamConfig team : config.teams) {
			JsonObject out = new JsonObject();
			out.addProperty("id", team.id);
			out.addProperty("name", team.name);
			out.addProperty("color", color(team));
			teams.add(out);
		}
		root.add("teams", teams);
		return GSON.toJson(root);
	}

	private static String color(TeamConfig team) {
		return String.format("#%06x", team.rgb());
	}

	private static JsonObject team(RaceManager race, TeamConfig team, Visibility visibility) {
		TeamProgress progress = race.progress(team.id);
		JsonObject out = new JsonObject();
		out.addProperty("id", team.id);
		out.addProperty("name", team.name);
		out.addProperty("color", color(team));
		out.addProperty("visibility", visibility.key());

		JsonArray members = new JsonArray();
		for (String name : team.players) {
			JsonObject member = new JsonObject();
			ServerPlayer online = race.server().getPlayerList().getPlayerByName(name);
			member.addProperty("name", online == null ? name : online.getName().getString());
			member.addProperty("online", online != null);
			members.add(member);
		}
		out.add("members", members);
		out.add("advancements", new JsonObject());
		if (!visibility.showsCount()) {
			return out;
		}

		if (progress.finishedAt != null) {
			out.addProperty("finished", true);
			Long finishedIn = race.state().finishTime(progress);
			if (finishedIn != null) {
				out.addProperty("finishedIn", finishedIn);
			}
		}

		int done = 0;
		JsonObject advancements = new JsonObject();
		for (Catalog.Entry entry : race.catalog().entries()) {
			Map<String, Earned> earned = progress.earnedFor(entry.id());
			if (earned.isEmpty()) {
				continue;
			}
			boolean isDone = entry.isDone(earned::containsKey);
			if (isDone) {
				done++;
			}
			if (!visibility.showsCompleted() || (!isDone && !visibility.showsCriteria())) {
				continue;
			}
			JsonObject adv = new JsonObject();
			adv.addProperty("done", isDone);
			if (isDone) {
				// The criterion that completed it is the most recent one.
				Earned last = earned.values().stream().max((a, b) -> Long.compare(a.at(), b.at())).orElseThrow();
				adv.addProperty("by", last.by());
				adv.addProperty("at", last.at());
			}
			advancements.add(entry.id(), adv);
			if (!visibility.showsCriteria()) {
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
