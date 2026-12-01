package dev.sponge.rivals.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import net.minecraft.world.scores.TeamColor;

/** User-editable config, stored as config/advancement_rivals.json. Field names are the JSON keys. */
public class RivalsConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final Pattern TEAM_ID = Pattern.compile("[a-z0-9_-]{1,16}");
	private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
	private static final List<String> PASSWORD_WORDS = List.of(
		"apple", "river", "stone", "cloud", "ember", "maple", "frost", "coral", "amber", "cedar",
		"delta", "flint", "grove", "haze", "ivory", "jade", "lotus", "moss", "nova", "opal"
	);

	public List<TeamConfig> teams = new ArrayList<>(List.of(
		new TeamConfig("red", "Red Team", "red", List.of()),
		new TeamConfig("blue", "Blue Team", "blue", List.of())
	));
	/** Most players a team may have when joining with commands, 0 for no limit. */
	public int maxTeamSize = 0;
	/** Let players pick a team themselves with /rivals join and /rivals leave. */
	public boolean playersChooseTeams = true;
	/** Stop players from joining or leaving teams once the race has started (ops still can). */
	public boolean lockTeamsOnStart = true;
	public PrivacyConfig privacy = new PrivacyConfig();
	public WebConfig web = new WebConfig();
	/** Advancement namespaces that are shared and count towards 100%. */
	public List<String> namespaces = new ArrayList<>(List.of("minecraft"));
	/** Advancement ids left out of the race. A trailing * matches a prefix, e.g. "minecraft:nether/*". */
	public List<String> exclude = new ArrayList<>();
	/** Give advancement rewards (XP, loot) to teammates too, not just the player who earned it. */
	public boolean shareRewards = false;
	/** Create vanilla scoreboard teams so names are colored in chat and tab list. */
	public boolean scoreboardTeams = true;
	/** Kick message for /rivals lock without a message. */
	public String lockMessage = "The play session is over, see you next time!";

	public static class TeamConfig {
		public String id;
		public String name;
		/** Vanilla color name (red, blue, gold, light_purple, ...) or hex "#RRGGBB". */
		public String color;
		/** Web UI login for this team. Plain text, compared case-insensitively. Generated when empty. */
		public String password;
		public List<String> players;

		public TeamConfig(String id, String name, String color, List<String> players) {
			this.id = id;
			this.name = name;
			this.color = color;
			this.players = new ArrayList<>(players);
		}

		public boolean hasPlayer(String playerName) {
			return players.stream().anyMatch(p -> p.equalsIgnoreCase(playerName));
		}

		public boolean checkPassword(String attempt) {
			return attempt != null && password.equalsIgnoreCase(attempt.trim());
		}

		/** RGB used in chat and the web UI. */
		public int rgb() {
			if (HEX_COLOR.matcher(color).matches()) {
				return Integer.parseInt(color.substring(1), 16);
			}
			return vanillaColor().rgb();
		}

		/** The configured vanilla color, or the closest one to a hex color (scoreboard teams only support these). */
		public TeamColor vanillaColor() {
			TeamColor named = TeamColor.byName(color.toLowerCase(Locale.ROOT));
			if (named != null) {
				return named;
			}
			int rgb = rgb();
			TeamColor best = TeamColor.WHITE;
			long bestDistance = Long.MAX_VALUE;
			for (TeamColor candidate : TeamColor.VALUES) {
				int other = candidate.rgb();
				long dr = ((rgb >> 16) & 0xff) - ((other >> 16) & 0xff);
				long dg = ((rgb >> 8) & 0xff) - ((other >> 8) & 0xff);
				long db = (rgb & 0xff) - (other & 0xff);
				long distance = dr * dr + dg * dg + db * db;
				if (distance < bestDistance) {
					bestDistance = distance;
					best = candidate;
				}
			}
			return best;
		}
	}

	/** What one viewer can see of a team that is not their own. */
	public enum Visibility {
		/** Only the team name, color and members. */
		@SerializedName("hidden") HIDDEN,
		/** Also the number of completed advancements and the finish time. */
		@SerializedName("summary") SUMMARY,
		/** Also which advancements are completed, by whom and when. */
		@SerializedName("completed") COMPLETED,
		/** Everything, including partial progress on progressive advancements. */
		@SerializedName("full") FULL;

		public boolean showsCount() {
			return compareTo(SUMMARY) >= 0;
		}

		public boolean showsCompleted() {
			return compareTo(COMPLETED) >= 0;
		}

		public boolean showsCriteria() {
			return this == FULL;
		}

		public String key() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	public static class PrivacyConfig {
		/** What a team member sees of the other teams (web UI, /rivals and chat announcements). */
		public Visibility otherTeams = Visibility.COMPLETED;
		/**
		 * What players without a team and web visitors who pick "Spectate" see of every team.
		 * "hidden" also turns off the spectator login on the web UI.
		 */
		public Visibility spectators = Visibility.SUMMARY;
	}

	public static class WebConfig {
		public boolean enabled = true;
		/** "shared" serves HTTP on the Minecraft port, "dedicated" opens its own port. */
		public String mode = "shared";
		/** Only used in dedicated mode. */
		public int port = 8080;
		/** Address players open in the browser, e.g. "http://play.example.com:25565/". Shown as a link in chat; empty to show a generic hint. */
		public String url = "";
		/** Page title of the web UI. */
		public String title = "Advancement Rivals";
		/** Optional web login that sees every team in full, e.g. for organizers or a stream. Empty disables it. */
		public String organizerPassword = "";
		/** Download the Minecraft client jar from Mojang once to render item icons. */
		public boolean downloadTextures = true;

		public boolean isShared() {
			return !"dedicated".equalsIgnoreCase(mode);
		}

		public boolean hasOrganizerLogin() {
			return organizerPassword != null && !organizerPassword.isBlank();
		}

		public boolean checkOrganizerPassword(String attempt) {
			return hasOrganizerLogin() && attempt != null && organizerPassword.trim().equalsIgnoreCase(attempt.trim());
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

	public boolean isExcluded(String advancementId) {
		for (String pattern : exclude) {
			if (pattern.endsWith("*") ? advancementId.startsWith(pattern.substring(0, pattern.length() - 1)) : advancementId.equals(pattern)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Loads the config, creating it with defaults if missing. Fills in generated passwords and
	 * writes the file back when anything was added, so the file always shows every option.
	 */
	public static RivalsConfig load(Path file) throws IOException {
		if (!Files.exists(file)) {
			RivalsConfig defaults = new RivalsConfig();
			defaults.validate();
			defaults.save(file);
			return defaults;
		}
		String json = Files.readString(file, StandardCharsets.UTF_8);
		RivalsConfig config;
		try {
			config = GSON.fromJson(json, RivalsConfig.class);
		} catch (JsonParseException e) {
			throw new IOException("Invalid JSON in " + file + ": " + e.getMessage(), e);
		}
		if (config == null) {
			throw new IOException("Config file is empty: " + file);
		}
		config.validate();
		// Write back only when something was added (new options, generated passwords), not for formatting.
		if (!GSON.toJsonTree(config).equals(JsonParser.parseString(json))) {
			config.save(file);
		}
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
		RivalsConfig defaults = new RivalsConfig();
		if (privacy == null) {
			privacy = defaults.privacy;
		}
		if (privacy.otherTeams == null) {
			privacy.otherTeams = defaults.privacy.otherTeams;
		}
		if (privacy.spectators == null) {
			privacy.spectators = defaults.privacy.spectators;
		}
		if (web == null) {
			web = defaults.web;
		}
		if (web.title == null || web.title.isBlank()) {
			web.title = defaults.web.title;
		}
		web.url = web.url == null ? "" : web.url.trim();
		if (!web.url.isEmpty()) {
			try {
				URI uri = new URI(web.url);
				if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
					throw new URISyntaxException(web.url, "must start with http:// or https://");
				}
			} catch (URISyntaxException e) {
				throw new IOException("web.url is not a valid address: " + e.getMessage());
			}
		}
		if (web.organizerPassword == null) {
			web.organizerPassword = "";
		}
		if (namespaces == null || namespaces.isEmpty()) {
			namespaces = defaults.namespaces;
		}
		if (exclude == null) {
			exclude = new ArrayList<>();
		}
		if (lockMessage == null || lockMessage.isBlank()) {
			lockMessage = defaults.lockMessage;
		}
		if (maxTeamSize < 0) {
			throw new IOException("maxTeamSize must be 0 (no limit) or more");
		}

		Map<String, String> playerTeams = new HashMap<>();
		List<String> ids = new ArrayList<>();
		for (TeamConfig team : teams) {
			if (team.id == null || !TEAM_ID.matcher(team.id).matches()) {
				throw new IOException("Team id \"" + team.id + "\" must be 1-16 characters of a-z, 0-9, _ or -");
			}
			if (ids.contains(team.id)) {
				throw new IOException("Two teams use the id " + team.id);
			}
			ids.add(team.id);
			if (team.name == null || team.name.isBlank()) {
				team.name = team.id;
			}
			if (team.color == null || team.color.isBlank()) {
				team.color = "white";
			}
			team.color = team.color.trim();
			if (TeamColor.byName(team.color.toLowerCase(Locale.ROOT)) == null && !HEX_COLOR.matcher(team.color).matches()) {
				throw new IOException("Team " + team.id + ": color \"" + team.color + "\" is not a vanilla color name or #RRGGBB");
			}
			if (team.password == null || team.password.isBlank()) {
				team.password = generatePassword();
			}
			team.password = team.password.trim();
			if (team.players == null) {
				team.players = new ArrayList<>();
			}
			for (String player : team.players) {
				String other = playerTeams.put(player.toLowerCase(Locale.ROOT), team.id);
				if (other != null) {
					throw new IOException("Player " + player + " is in both " + other + " and " + team.id);
				}
			}
		}
	}

	private static String generatePassword() {
		SecureRandom random = new SecureRandom();
		return PASSWORD_WORDS.get(random.nextInt(PASSWORD_WORDS.size())) + "-" + (10 + random.nextInt(90));
	}
}
