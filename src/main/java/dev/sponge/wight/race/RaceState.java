package dev.sponge.wight.race;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Persistent race data, stored in the world folder. The team criteria maps are the source of
 * truth for what each team has earned; player advancement files are kept in sync with them.
 */
public class RaceState {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public Long startedAt;
	/** Lowercase names of players whose advancements are mirrored from their team on join. */
	public Set<String> knownPlayers = new HashSet<>();
	public Map<String, TeamProgress> teams = new LinkedHashMap<>();
	/** Kick message while the server is locked between play sessions, null when unlocked. */
	public String lockMessage;

	public static class TeamProgress {
		public Long finishedAt;
		/** advancement id -> criterion name -> who earned it and when. */
		public Map<String, Map<String, Earned>> criteria = new LinkedHashMap<>();

		public boolean has(String advancement, String criterion) {
			Map<String, Earned> earned = criteria.get(advancement);
			return earned != null && earned.containsKey(criterion);
		}

		public Map<String, Earned> earnedFor(String advancement) {
			return criteria.getOrDefault(advancement, Map.of());
		}
	}

	public record Earned(String by, long at) {
	}

	public TeamProgress team(String id) {
		return teams.computeIfAbsent(id, k -> new TeamProgress());
	}

	public boolean isKnown(String playerName) {
		return knownPlayers.contains(playerName.toLowerCase(Locale.ROOT));
	}

	public void markKnown(String playerName) {
		knownPlayers.add(playerName.toLowerCase(Locale.ROOT));
	}

	public static RaceState load(Path file) throws IOException {
		if (!Files.exists(file)) {
			return new RaceState();
		}
		RaceState state = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), RaceState.class);
		if (state == null) {
			return new RaceState();
		}
		if (state.knownPlayers == null) {
			state.knownPlayers = new HashSet<>();
		}
		if (state.teams == null) {
			state.teams = new LinkedHashMap<>();
		}
		return state;
	}

	public void save(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Path temp = file.resolveSibling(file.getFileName() + ".tmp");
		Files.writeString(temp, GSON.toJson(this), StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}
}
