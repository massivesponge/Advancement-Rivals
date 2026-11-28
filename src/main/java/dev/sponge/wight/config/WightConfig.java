package dev.sponge.wight.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** User-editable config, stored as config/wight.json. Field names are the JSON keys. */
public class WightConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	public List<TeamConfig> teams = new ArrayList<>(List.of(
		new TeamConfig("red", "Red Team", "red", "apple", List.of("PlayerOne", "PlayerTwo", "PlayerThree", "PlayerFour")),
		new TeamConfig("blue", "Blue Team", "blue", "river", List.of("PlayerFive", "PlayerSix", "PlayerSeven", "PlayerEight"))
	));
	public WebConfig web = new WebConfig();
	/** Advancement namespaces that are shared and count towards 100%. */
	public List<String> namespaces = new ArrayList<>(List.of("minecraft"));
	/** Give advancement rewards (XP, loot) to teammates too, not just the player who earned it. */
	public boolean shareRewards = false;
	/** Create vanilla scoreboard teams so names are colored in chat and tab list. */
	public boolean scoreboardTeams = true;

	public static class TeamConfig {
		public String id;
		public String name;
		/** Vanilla color name: red, blue, green, gold, aqua, light_purple, ... */
		public String color;
		/** Web UI login for this team. Plain text, compared case-insensitively. */
		public String password;
		public List<String> players;

		public TeamConfig(String id, String name, String color, String password, List<String> players) {
			this.id = id;
			this.name = name;
			this.color = color;
			this.password = password;
			this.players = new ArrayList<>(players);
		}

		public boolean hasPlayer(String playerName) {
			return players.stream().anyMatch(p -> p.equalsIgnoreCase(playerName));
		}

		public boolean checkPassword(String attempt) {
			return attempt != null && password.equalsIgnoreCase(attempt.trim());
		}
	}

	public static class WebConfig {
		public boolean enabled = true;
		/** "shared" serves HTTP on the Minecraft port, "dedicated" opens its own port. */
		public String mode = "shared";
		/** Only used in dedicated mode. */
		public int port = 8080;
		/** Download the Minecraft client jar from Mojang once to render item icons. */
		public boolean downloadTextures = true;

		public boolean isShared() {
			return !"dedicated".equalsIgnoreCase(mode);
		}
	}

	public Optional<TeamConfig> teamOf(String playerName) {
		return teams.stream().filter(t -> t.hasPlayer(playerName)).findFirst();
	}

	public Optional<TeamConfig> team(String id) {
		return teams.stream().filter(t -> t.id.equals(id)).findFirst();
	}

	public boolean tracksNamespace(String namespace) {
		return namespaces.contains(namespace.toLowerCase(Locale.ROOT));
	}

	public static WightConfig load(Path file) throws IOException {
		if (!Files.exists(file)) {
			WightConfig defaults = new WightConfig();
			defaults.save(file);
			return defaults;
		}
		WightConfig config = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), WightConfig.class);
		if (config == null) {
			throw new IOException("Config file is empty: " + file);
		}
		config.validate();
		return config;
	}

	public void save(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
	}

	private void validate() throws IOException {
		if (teams == null || teams.isEmpty()) {
			throw new IOException("Config needs at least one team");
		}
		if (web == null) {
			web = new WebConfig();
		}
		if (namespaces == null || namespaces.isEmpty()) {
			namespaces = new ArrayList<>(List.of("minecraft"));
		}
		for (TeamConfig team : teams) {
			if (team.id == null || team.id.isBlank()) {
				throw new IOException("Every team needs an id");
			}
			if (team.name == null) {
				team.name = team.id;
			}
			if (team.password == null || team.password.isBlank()) {
				throw new IOException("Team " + team.id + " needs a password (used to log in to the web UI)");
			}
			team.password = team.password.trim();
			if (team.color == null) {
				team.color = "white";
			}
			if (team.players == null) {
				team.players = new ArrayList<>();
			}
		}
	}
}
