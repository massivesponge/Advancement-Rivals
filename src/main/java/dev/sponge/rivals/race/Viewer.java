package dev.sponge.rivals.race;

import org.jspecify.annotations.Nullable;

/**
 * Who is looking at the race: a team member, a spectator (no team), or an organizer (ops without
 * a team, or the web organizer login). Decides what they can see of each team, see
 * {@link RaceManager#visibility(Viewer, dev.sponge.rivals.config.RivalsConfig.TeamConfig)}.
 */
public record Viewer(Kind kind, @Nullable String teamId) {
	public enum Kind {
		TEAM, SPECTATOR, ORGANIZER
	}

	public static final Viewer SPECTATOR = new Viewer(Kind.SPECTATOR, null);
	public static final Viewer ORGANIZER = new Viewer(Kind.ORGANIZER, null);

	public static Viewer team(String teamId) {
		return new Viewer(Kind.TEAM, teamId);
	}

	public boolean isMemberOf(String teamId) {
		return kind == Kind.TEAM && teamId.equals(this.teamId);
	}

	/** Stable key, also used by the web UI to log in: a team id, "@spectator" or "@organizer". */
	public String key() {
		return switch (kind) {
			case TEAM -> teamId;
			case SPECTATOR -> "@spectator";
			case ORGANIZER -> "@organizer";
		};
	}
}
