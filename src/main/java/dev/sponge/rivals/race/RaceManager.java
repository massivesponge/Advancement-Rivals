package dev.sponge.rivals.race;

import dev.sponge.rivals.AdvancementRivals;
import dev.sponge.rivals.config.RivalsConfig;
import dev.sponge.rivals.config.RivalsConfig.TeamConfig;
import dev.sponge.rivals.config.RivalsConfig.Visibility;
import dev.sponge.rivals.race.RaceState.Earned;
import dev.sponge.rivals.race.RaceState.TeamProgress;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.CriterionProgress;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.scores.PlayerTeam;
import org.jspecify.annotations.Nullable;

/**
 * Owns the race: keeps each team's combined criteria and pushes them to every teammate.
 * All methods must be called on the server thread.
 */
public class RaceManager {
	private static final int SAVE_INTERVAL_TICKS = 20 * 30;
	private static final String SCOREBOARD_PREFIX = "rivals_";

	/** True while we award or revoke criteria ourselves, so the mixin does not echo them back. */
	private static boolean syncing;

	private final MinecraftServer server;
	private final Path configFile;
	private final Path stateFile;
	private RivalsConfig config;
	private RaceState state;
	private Catalog catalog;
	private boolean stateDirty;
	private volatile long version = 1;
	private long savedTick;

	public RaceManager(MinecraftServer server, Path configFile, RivalsConfig config) throws IOException {
		this.server = server;
		this.configFile = configFile;
		this.config = config;
		Path worldDir = server.getWorldPath(LevelResource.ROOT);
		this.stateFile = worldDir.resolve(AdvancementRivals.MOD_ID).resolve("state.json");
		Path legacyState = worldDir.resolve("wight").resolve("race.json");
		this.state = RaceState.load(Files.exists(stateFile) || !Files.exists(legacyState) ? stateFile : legacyState);
		if (isLocked() && !state.isPaused() && state.startedAt != null) {
			// Saves from before locks paused the clock: stop it from now on.
			state.pause(System.currentTimeMillis());
			stateDirty = true;
		} else if (!isLocked() && state.isPaused()) {
			// Paused by a clean shutdown (see onServerStopping): the clock runs again from now.
			state.resume(System.currentTimeMillis());
			stateDirty = true;
		}
		this.catalog = Catalog.build(server.getAdvancements().tree(), config);
		applyScoreboardTeams();
		AdvancementRivals.LOGGER.info("Tracking {} advancements across {} teams", catalog.total(), config.teams.size());
	}

	public static boolean isSyncing() {
		return syncing;
	}

	public RivalsConfig config() {
		return config;
	}

	public RaceState state() {
		return state;
	}

	public Catalog catalog() {
		return catalog;
	}

	public MinecraftServer server() {
		return server;
	}

	/** Bumped on every visible change; the web UI uses it to skip unchanged polls. */
	public long version() {
		return version;
	}

	public void markChanged() {
		version++;
	}

	public void reloadConfig() throws IOException {
		config = RivalsConfig.load(configFile);
		rebuildCatalog();
		applyScoreboardTeams();
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			onJoin(player);
		}
	}

	public void rebuildCatalog() {
		catalog = Catalog.build(server.getAdvancements().tree(), config);
		markChanged();
	}

	public Optional<TeamConfig> teamOf(ServerPlayer player) {
		return config.teamOf(player.getName().getString());
	}

	public TeamProgress progress(String teamId) {
		return state.team(teamId);
	}

	public int doneCount(String teamId) {
		TeamProgress team = progress(teamId);
		int done = 0;
		for (Catalog.Entry entry : catalog.entries()) {
			if (entry.isDone(c -> team.has(entry.id(), c))) {
				done++;
			}
		}
		return done;
	}

	// ---- privacy ----

	public Viewer viewerOf(ServerPlayer player) {
		Optional<TeamConfig> team = teamOf(player);
		if (team.isPresent()) {
			return Viewer.team(team.get().id);
		}
		return isOp(player) ? Viewer.ORGANIZER : Viewer.SPECTATOR;
	}

	/** What {@code viewer} may see of {@code team}. Own team and organizers see everything. */
	public Visibility visibility(Viewer viewer, TeamConfig team) {
		return switch (viewer.kind()) {
			case ORGANIZER -> Visibility.FULL;
			case TEAM -> viewer.isMemberOf(team.id) ? Visibility.FULL : config.privacy.otherTeams;
			case SPECTATOR -> config.privacy.spectators;
		};
	}

	private boolean isOp(ServerPlayer player) {
		return server.getPlayerList().isOp(player.nameAndId());
	}

	/** Sends a message to every online player who can see at least {@code needed} of the team. */
	private void sendToViewers(TeamConfig team, Predicate<Visibility> needed, Component message) {
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (needed.test(visibility(viewerOf(player), team))) {
				player.sendSystemMessage(message);
			}
		}
	}

	/**
	 * Called instead of the vanilla "has made the advancement" broadcast for team members. Only
	 * players who are allowed to see the team's completed advancements get the message.
	 */
	public void announce(ServerPlayer player, AdvancementHolder holder, DisplayInfo display) {
		if (!display.announceToChat() || !player.level().getGameRules().get(GameRules.SHOW_ADVANCEMENT_MESSAGES)) {
			return;
		}
		Component message = display.type().createAnnouncement(holder, player);
		Optional<TeamConfig> team = teamOf(player);
		if (team.isEmpty() || !Catalog.isShared(holder, config)) {
			server.getPlayerList().broadcastSystemMessage(message, false);
			return;
		}
		sendToViewers(team.get(), Visibility::showsCompleted, message);
		server.sendSystemMessage(message);
	}

	// ---- advancement hooks (called from the PlayerAdvancements mixin) ----

	public void onCriterionGranted(ServerPlayer player, AdvancementHolder holder, String criterion) {
		Optional<TeamConfig> team = teamOf(player);
		if (team.isEmpty() || !shares(holder, criterion)) {
			return;
		}
		if (record(team.get(), holder, criterion, player.getName().getString(), System.currentTimeMillis())) {
			pushToTeam(team.get(), holder, criterion, true);
			checkFinished(team.get());
		}
	}

	public void onCriterionRevoked(ServerPlayer player, AdvancementHolder holder, String criterion) {
		Optional<TeamConfig> team = teamOf(player);
		if (team.isEmpty() || !shares(holder, criterion)) {
			return;
		}
		TeamProgress progress = progress(team.get().id);
		Map<String, Earned> earned = progress.criteria.get(holder.id().toString());
		if (earned != null && earned.remove(criterion) != null) {
			if (earned.isEmpty()) {
				progress.criteria.remove(holder.id().toString());
			}
			progress.finishedAt = null;
			progress.finishedIn = null;
			changed();
			pushToTeam(team.get(), holder, criterion, false);
		}
	}

	private boolean shares(AdvancementHolder holder, String criterion) {
		return Catalog.isShared(holder, config) && holder.value().criteria().containsKey(criterion);
	}

	private boolean record(TeamConfig team, AdvancementHolder holder, String criterion, String by, long at) {
		Map<String, Earned> earned = progress(team.id).criteria.computeIfAbsent(holder.id().toString(), k -> new HashMap<>());
		if (earned.containsKey(criterion)) {
			return false;
		}
		earned.put(criterion, new Earned(by, at));
		changed();
		return true;
	}

	private void pushToTeam(TeamConfig team, AdvancementHolder holder, String criterion, boolean grant) {
		for (ServerPlayer member : onlineMembers(team)) {
			withSync(() -> {
				if (grant) {
					member.getAdvancements().award(holder, criterion);
				} else {
					member.getAdvancements().revoke(holder, criterion);
				}
			});
		}
	}

	private static void withSync(Runnable action) {
		boolean previous = syncing;
		syncing = true;
		try {
			action.run();
		} finally {
			syncing = previous;
		}
	}

	// ---- players ----

	/**
	 * A player's first time in the race merges their existing progress into the team. After that,
	 * their advancements are made identical to the team's, which also applies resets and revokes
	 * that happened while they were offline.
	 */
	public void onJoin(ServerPlayer player) {
		markChanged();
		Optional<TeamConfig> teamConfig = teamOf(player);
		if (teamConfig.isEmpty()) {
			return;
		}
		TeamConfig team = teamConfig.get();
		String name = player.getName().getString();
		PlayerAdvancements advancements = player.getAdvancements();

		if (!state.isKnown(name)) {
			for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
				if (!Catalog.isShared(holder, config)) {
					continue;
				}
				AdvancementProgress progress = advancements.getOrStartProgress(holder);
				for (String criterion : progress.getCompletedCriteria()) {
					CriterionProgress criterionProgress = progress.getCriterion(criterion);
					Instant obtained = criterionProgress == null ? null : criterionProgress.getObtained();
					long at = obtained == null ? System.currentTimeMillis() : obtained.toEpochMilli();
					if (record(team, holder, criterion, name, at)) {
						pushToTeam(team, holder, criterion, true);
					}
				}
			}
			state.markKnown(name);
			changed();
		}

		mirrorTeam(player, team);
		checkFinished(team);
	}

	private void mirrorTeam(ServerPlayer player, TeamConfig team) {
		TeamProgress progress = progress(team.id);
		PlayerAdvancements advancements = player.getAdvancements();
		withSync(() -> {
			for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
				if (!Catalog.isShared(holder, config)) {
					continue;
				}
				String id = holder.id().toString();
				AdvancementProgress playerProgress = advancements.getOrStartProgress(holder);
				for (String criterion : holder.value().criteria().keySet()) {
					CriterionProgress criterionProgress = playerProgress.getCriterion(criterion);
					boolean has = criterionProgress != null && criterionProgress.isDone();
					boolean wanted = progress.has(id, criterion);
					if (wanted && !has) {
						advancements.award(holder, criterion);
					} else if (!wanted && has) {
						advancements.revoke(holder, criterion);
					}
				}
			}
		});
	}

	public List<ServerPlayer> onlineMembers(TeamConfig team) {
		return server.getPlayerList().getPlayers().stream().filter(p -> team.hasPlayer(p.getName().getString())).toList();
	}

	public boolean isOnline(String playerName) {
		return server.getPlayerList().getPlayerByName(playerName) != null;
	}

	// ---- team membership ----

	/** Why players may not change teams themselves right now, or null if they may. */
	public @Nullable String selfServiceRefusal() {
		if (!config.playersChooseTeams) {
			return "Teams are assigned by the organizers";
		}
		if (config.lockTeamsOnStart && state.startedAt != null) {
			return "Teams are locked while the race is running";
		}
		return null;
	}

	/** Puts a player on a team (removing them from any other) and saves the config. */
	public void joinTeam(String playerName, TeamConfig team) throws IOException {
		if (team.hasPlayer(playerName)) {
			throw new IOException(playerName + " is already on " + team.name);
		}
		if (config.maxTeamSize > 0 && team.players.size() >= config.maxTeamSize) {
			throw new IOException(team.name + " is full (" + config.maxTeamSize + " players)");
		}
		for (TeamConfig other : config.teams) {
			other.players.removeIf(p -> p.equalsIgnoreCase(playerName));
		}
		team.players.add(playerName);
		membershipChanged(playerName);
	}

	/** Removes a player from their team and saves the config. Returns the team they left. */
	public TeamConfig leaveTeam(String playerName) throws IOException {
		TeamConfig team = config.teamOf(playerName).orElseThrow(() -> new IOException(playerName + " is not on a team"));
		team.players.removeIf(p -> p.equalsIgnoreCase(playerName));
		membershipChanged(playerName);
		return team;
	}

	private void membershipChanged(String playerName) throws IOException {
		config.save(configFile);
		applyScoreboardTeams();
		ServerPlayer online = server.getPlayerList().getPlayerByName(playerName);
		if (online != null) {
			onJoin(online);
		}
		markChanged();
	}

	// ---- race control ----

	public void start() {
		long now = System.currentTimeMillis();
		state.startedAt = now;
		state.pausedMs = 0;
		state.pausedAt = null;
		if (isLocked()) {
			state.pause(now);
		}
		changed();
		broadcast(Component.literal("The advancement race has started!").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
	}

	/** Current race time with pauses excluded, null before /rivals start. */
	public @Nullable Long elapsed() {
		return state.elapsed(System.currentTimeMillis());
	}

	// ---- session lock ----

	public boolean isLocked() {
		return state.lockMessage != null;
	}

	/**
	 * Pauses the race clock, refuses new logins from non-ops and kicks non-ops who are online.
	 * Returns how many were kicked.
	 */
	public int lock(@Nullable String message) {
		state.lockMessage = message == null || message.isBlank() ? config.lockMessage : message.trim();
		state.pause(System.currentTimeMillis());
		changed();
		save();
		Component reason = lockReason();
		int kicked = 0;
		for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
			if (!isOp(player)) {
				player.connection.disconnect(reason);
				kicked++;
			}
		}
		return kicked;
	}

	/** Lets players join again and resumes the race clock. */
	public void unlock() {
		state.lockMessage = null;
		state.resume(System.currentTimeMillis());
		changed();
		save();
	}

	/** Pauses the clock while the server is down. A lock already paused it; otherwise the next start resumes it. */
	public void onServerStopping() {
		state.pause(System.currentTimeMillis());
		save();
	}

	/** Login refusal message while locked, null if this player may join. Ops always may. */
	public @Nullable Component checkLogin(NameAndId player) {
		if (!isLocked() || server.getPlayerList().isOp(player)) {
			return null;
		}
		return lockReason();
	}

	private Component lockReason() {
		return Component.literal(state.lockMessage);
	}

	/** Clears all team progress and revokes shared advancements from every team member. */
	public void reset() {
		state.startedAt = null;
		state.pausedMs = 0;
		state.pausedAt = null;
		state.teams.clear();
		state.knownPlayers.clear();
		for (TeamConfig team : config.teams) {
			team.players.forEach(state::markKnown);
		}
		changed();
		for (TeamConfig team : config.teams) {
			for (ServerPlayer member : onlineMembers(team)) {
				mirrorTeam(member, team);
			}
		}
	}

	private void checkFinished(TeamConfig team) {
		TeamProgress progress = progress(team.id);
		if (progress.finishedAt != null || catalog.total() == 0 || doneCount(team.id) < catalog.total()) {
			return;
		}
		progress.finishedAt = System.currentTimeMillis();
		progress.finishedIn = state.elapsed(progress.finishedAt);
		changed();
		String time = progress.finishedIn == null ? "" : " in " + formatDuration(progress.finishedIn);
		Component title = Component.literal(team.name).withStyle(s -> s.withColor(team.rgb()).withBold(true));
		Component message = Component.empty().append(title).append(Component.literal(" completed all advancements" + time + "!").withStyle(ChatFormatting.GOLD));
		Component subtitle = Component.literal("100% complete" + time);
		server.sendSystemMessage(message);
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (visibility(viewerOf(player), team).showsCount()) {
				player.sendSystemMessage(message);
				player.connection.send(new ClientboundSetTitleTextPacket(title));
				player.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
			}
		}
	}

	private void broadcast(Component message) {
		server.getPlayerList().broadcastSystemMessage(message, false);
	}

	public static String formatDuration(long millis) {
		Duration d = Duration.ofMillis(Math.max(0, millis));
		return String.format("%d:%02d:%02d", d.toHours(), d.toMinutesPart(), d.toSecondsPart());
	}

	/** Keeps vanilla teams rivals_<id> in sync with the config: colors, names and members. */
	private void applyScoreboardTeams() {
		ServerScoreboard scoreboard = server.getScoreboard();
		for (PlayerTeam existing : List.copyOf(scoreboard.getPlayerTeams())) {
			String name = existing.getName();
			if (name.startsWith(SCOREBOARD_PREFIX) && (!config.scoreboardTeams || config.team(name.substring(SCOREBOARD_PREFIX.length())).isEmpty())) {
				scoreboard.removePlayerTeam(existing);
			}
		}
		if (!config.scoreboardTeams) {
			return;
		}
		for (TeamConfig team : config.teams) {
			String name = SCOREBOARD_PREFIX + team.id;
			PlayerTeam playerTeam = scoreboard.getPlayerTeam(name);
			if (playerTeam == null) {
				playerTeam = scoreboard.addPlayerTeam(name);
			}
			playerTeam.setDisplayName(Component.literal(team.name));
			playerTeam.setColor(Optional.of(team.vanillaColor()));
			for (String member : List.copyOf(playerTeam.getPlayers())) {
				if (!team.hasPlayer(member)) {
					scoreboard.removePlayerFromTeam(member, playerTeam);
				}
			}
			for (String player : team.players) {
				scoreboard.addPlayerToTeam(player, playerTeam);
			}
		}
	}

	// ---- persistence ----

	private void changed() {
		stateDirty = true;
		markChanged();
	}

	public void tick(long tick) {
		if (stateDirty && tick - savedTick >= SAVE_INTERVAL_TICKS) {
			save();
			savedTick = tick;
		}
	}

	public void save() {
		try {
			state.save(stateFile);
			stateDirty = false;
		} catch (IOException e) {
			AdvancementRivals.LOGGER.error("Could not save race state to {}", stateFile, e);
		}
	}

	public @Nullable TeamConfig team(String id) {
		return config.team(id).orElse(null);
	}
}
