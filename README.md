# Advancement Rivals

Server-side Fabric mod for Minecraft 26.3: teams race each other to 100% advancements.

- Teammates share advancement progress per criterion. This includes progressive
  ones like Adventuring Time, Monsters Hunted, Two by Two and A Balanced Diet:
  biomes, mobs and foods from every teammate count together.
- Any number of teams of any size, with vanilla or hex colors. Players can pick
  a team themselves (`/rivals join`) or ops assign them.
- Configurable privacy: decide how much teams (and spectators) see of each
  other, from everything down to just the team name. Applies to the web page,
  `/rivals` and the chat announcements.
- A live progress page in the browser, served on the Minecraft port. Each team
  logs in with its own password; optional spectator and organizer logins.
- Standings in chat with `/rivals`, with a link to the web page.
- Vanilla clients. Only the server needs the mod (plus Fabric API).

![Web UI: team standings and advancements per category](docs/screenshots/overview.png)

## Quick start

This assumes you already have a Fabric 26.3 server (loader 0.20.1+, Java 25).

1. **Add the mods.** Put [Fabric API](https://modrinth.com/mod/fabric-api)
   for 26.3 and the Advancement Rivals jar in the server's `mods/` folder.

2. **Start the server once.** This creates `config/advancement_rivals.json`
   with two empty teams (`red` and `blue`) and a generated password for each.

3. **Set up the teams.** Either let players join with `/rivals join <team>`,
   or edit the config (see [Config](#config)) and run `/rivals reload`:
   - Add, remove or rename teams and set their colors.
   - Optionally put each player's exact Minecraft username in their team's
     `players` list (case doesn't matter), and set `maxTeamSize`.
   - Pick the [privacy](#privacy) levels.

   If the config is invalid the error is shown and the old config stays
   active. If it was already invalid when the server started, the mod is
   disabled (the error is in the server log): fix the config and restart.

4. **Start the race.** Once everyone is ready, run `/rivals start`. This starts
   the timer used for the finish times and (by default) locks the teams. The
   timer is paused while the server is locked (`/rivals lock`) and while it is
   stopped: a clean shutdown pauses it and the next start resumes it (unless the
   server is locked). After a crash the downtime counts as race time.

5. **Share the web UI.** The URL is `http://<server-address>:<port>/`, the same
   address and port players use to connect, e.g. `http://play.example.com:25565/`.
   Put it in `web.url` so `/rivals` shows it as a clickable link. Each player
   can see their team's password with `/rivals password`.

**Tip:** use a fresh world. The first time a player joins a team, all the
progress they already have is merged into their team's progress. If players
have already played on the world, run `/rivals reset confirm` before `/rivals start`.

## Config

`config/advancement_rivals.json`. Missing options are filled in with their
defaults when the config is loaded.

```json
{
  "teams": [
    {"id": "red",  "name": "Red Team",  "color": "red",     "password": "apple-12", "players": ["Alice", "Bob"]},
    {"id": "blue", "name": "Blue Team", "color": "#3c8cff", "password": "river-34", "players": ["Erin", "Frank"]},
    {"id": "gold", "name": "Gold Team", "color": "gold",    "password": "",         "players": []}
  ],
  "maxTeamSize": 4,
  "playersChooseTeams": true,
  "lockTeamsOnStart": true,
  "privacy": {"otherTeams": "completed", "spectators": "summary"},
  "web": {
    "enabled": true, "mode": "shared", "port": 8080, "url": "http://play.example.com:25565/",
    "title": "Advancement Rivals", "organizerPassword": "", "downloadTextures": true
  },
  "namespaces": ["minecraft"],
  "exclude": [],
  "shareRewards": false,
  "scoreboardTeams": true,
  "lockMessage": "The play session is over, see you next time!"
}
```

| Key | Default | Meaning |
|---|---|---|
| `teams[].id` | | Short id used in commands and the web UI: 1-16 of `a-z 0-9 _ -`. |
| `teams[].name` | id | Display name. |
| `teams[].color` | `white` | Vanilla color name (`red`, `blue`, `green`, `gold`, `aqua`, `light_purple`, ...) or hex `#RRGGBB`. Hex colors use the closest vanilla color for name tags in chat and tab. |
| `teams[].password` | generated | Web UI login for the team. Plain text and not case-sensitive, so use a simple word that isn't used anywhere else. Left empty, a password is generated and written to the config. |
| `teams[].players` | `[]` | Player names (case-insensitive). Players who aren't on any team can still play, but their advancements aren't tracked or shared. |
| `maxTeamSize` | `0` | Most players per team when joining with commands. `0` for no limit. |
| `playersChooseTeams` | `true` | Players may use `/rivals join` and `/rivals leave`. If `false` only ops assign teams. |
| `lockTeamsOnStart` | `true` | Players can no longer join or leave teams once the race has started (ops still can). |
| `privacy.otherTeams` | `completed` | What a team member sees of the other teams. See [Privacy](#privacy). |
| `privacy.spectators` | `summary` | What players without a team, and web visitors who choose "Spectate", see of every team. `hidden` also turns the spectator web login off. |
| `web.enabled` | `true` | Serve the web UI. |
| `web.mode` | `shared` | `shared`: web UI on the Minecraft port. `dedicated`: own port `web.port`. |
| `web.url` | empty | Address players open in the browser. Shown as a clickable link by `/rivals` and `/rivals password`. Empty shows `http://<server address>:<port>/` instead. |
| `web.title` | `Advancement Rivals` | Page title of the web UI. |
| `web.organizerPassword` | empty | Optional web login that sees every team in full, for organizers or a stream. Empty disables it. |
| `web.downloadTextures` | `true` | Download the client jar from Mojang once (into `advancement_rivals-cache/`) for item icons. |
| `namespaces` | `["minecraft"]` | Advancement namespaces that are shared and count towards 100%. Recipe advancements are never shared. |
| `exclude` | `[]` | Advancement ids left out of the race (not shared, not counted). A trailing `*` matches a prefix, e.g. `"minecraft:end/*"`. |
| `shareRewards` | `false` | Also give advancement XP/loot rewards to teammates (default: only the earner). |
| `scoreboardTeams` | `true` | Create vanilla teams `rivals_<id>` so names are colored in chat and tab. |
| `lockMessage` | | Kick message for `/rivals lock` without a message. |

Changes to `web.enabled`, `web.mode`, `web.port` and `web.downloadTextures`
need a restart; everything else applies with `/rivals reload`.

## Privacy

Every viewer sees their own team in full. What they see of other teams depends
on who they are:

| Viewer | Sees other teams at level |
|---|---|
| Team member (in game or web) | `privacy.otherTeams` |
| Player without a team, web "Spectate" | `privacy.spectators` |
| Op without a team, server console, web "Organizer" login | `full` |

Ops who are on a team are treated like any other team member.

| Level | What is visible of a team |
|---|---|
| `full` | Everything, including partial progress of progressive advancements (which biomes, mobs, ...). |
| `completed` | Which advancements are completed, by whom and when. Not partial progress. |
| `summary` | Only the number of completed advancements and the finish time. |
| `hidden` | Only the name, color and members. |

The vanilla "has made the advancement" chat message for team members only goes
to players who can see that team at `completed` or above, and the "completed
all advancements" message to players who can see it at `summary` or above.

## Web UI

Open `http://<server-address>:<minecraft-port>/`, e.g. `http://play.example.com:25565/`.

Pick your team and enter its password, use the organizer login, or click
"Spectate" (if `privacy.spectators` isn't `hidden`). The browser remembers the login.

![Login](docs/screenshots/login.png)

The page shows each team's progress, every advancement per category (hover
for who earned it and when), the progressive advancements with their
criteria, and a feed of recent advancements. It updates live.

Two more pages:

- **Players**: each player's contribution per team. Shows how many advancements
  they completed (and the share of the team's total), how many were challenges,
  how many criteria they earned first, and how much they added to each
  progressive advancement (e.g. 17/56 biomes for Adventuring Time).
- **Log**: the full progress history, newest first, grouped by day. Every
  criterion is listed, so each biome, mob and food appears as its own entry. It
  can be filtered by team and player, or set to "Advancements only", and
  exported with "Download CSV".

**Save as HTML** (top right) downloads the page as a single HTML file with the
race data, font, icons and player heads built in. It works offline, so it's a
good way to keep or share the results after the server is gone. It saves exactly
what your login can see, so the privacy settings carry over, and no passwords
are included.

**Rewind** (top right) shows the race as it was at any earlier moment, e.g.
a fresh 0% page for the start of a video. Drag the timeline, step through it,
or press Play to replay the whole race in about 30 seconds. "Hide" hides the
timeline for recording (press `R` or click Rewind to bring it back), "Live"
goes back to the current state. Opening the page with `?rewind=start` or
`?rewind=2026-12-06T18:00` (local time) starts rewound with the timeline
hidden. This also works in saved HTML files. Use a login that sees the teams
at `completed` or `full` (e.g. the organizer login): teams only seen as a
`summary` count have no history, so they show as `?` while rewound.

Credit goes to the first teammate who earned a criterion (it is shared with the
rest right away). An advancement counts for whoever earned its last criterion.
Progress a player had before joining a team counts as theirs. Privacy applies
here too: for teams you see at `completed`, only completed advancements are
shown (no criteria).

![Progressive advancements and recent feed](docs/screenshots/progress.png)

These screenshots show the Red Team's view with `privacy.otherTeams` set to
`completed`: the other teams' completed advancements are visible, but not
their partial progress (`?`).

In `shared` mode the first bytes of each new connection are checked: HTTP
requests go to the web UI, everything else goes to Minecraft untouched. This
only serves plain HTTP. If a proxy in front of the server only passes Minecraft
traffic (Velocity, BungeeCord, TCPShield and similar), use `dedicated` mode and
open `web.port`.

## Commands

| Command | Who | What |
|---|---|---|
| `/rivals` | everyone | Standings in chat (as far as privacy allows), race time and the web UI link |
| `/rivals teams` | everyone | List teams, sizes and members |
| `/rivals join <team>` | players | Join a team (if `playersChooseTeams`, respects `maxTeamSize` and `lockTeamsOnStart`) |
| `/rivals leave` | players | Leave your team |
| `/rivals password` | team members | Show your team's web UI password (click to copy) |
| `/rivals team add <team> <player>` | ops | Put a player on a team (they may be offline) |
| `/rivals team remove <player>` | ops | Take a player off their team |
| `/rivals start` | ops | Start the race timer |
| `/rivals reset confirm` | ops | Clear all team progress and revoke shared advancements from every team member (offline players are reset when they join) |
| `/rivals lock [message]` | ops | End the play session: pause the race timer, kick all non-ops and refuse their logins until unlocked. Survives restarts; the web UI stays up |
| `/rivals unlock` | ops | Start the play session: resume the race timer and let players join again |
| `/rivals reload` | ops | Reload the config |

Team changes made with commands are saved to the config file.

## How sharing works

- Team progress is kept in `<world>/advancement_rivals/state.json` and is the source of truth.
- When a team member earns a criterion, every online teammate gets it too.
  Only the earner gets the chat announcement and (by default) the rewards.
- On a player's first join, their existing progress is merged into the team.
  On later joins (and when they switch teams) their advancements are made
  identical to the team's, so catch-up, revokes and resets also apply to
  players who were offline.
- `/advancement revoke` on a team member revokes for the whole team.

## Development

`./gradlew build` provisions JDK 25 automatically (Gradle toolchains). The jar
ends up in `build/libs/`.

`./gradlew runTestServer` starts a dev server in `run/` with a test-only helper
mod (`src/testmod`, not part of the built jar). It serves the web files straight
from `src/main/resources/web`, and has commands for testing without a client:

- `/rtest join <name>` and `/rtest leave <name>`: mock players
- `/rtest fill`: mock players for every configured team member

Inspired by [AATool](https://github.com/DarwinBaker/AATool) by Darwin Baker.

The web font is [Monocraft](https://github.com/IdreesInc/Monocraft) (OFL 1.1,
see `src/main/resources/web/Monocraft-LICENSE.txt`).
