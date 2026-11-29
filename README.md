# Wight

Server-side Fabric mod for Minecraft 26.3: a team race to 100% advancements.

- Teammates share advancement progress per criterion. This includes progressive
  ones like Adventuring Time, Monsters Hunted, Two by Two and A Balanced Diet:
  biomes, mobs and foods from every teammate count together.
- A live progress page in the browser, served on the Minecraft port. Each team
  logs in with its own password and only sees which advancements the other
  teams have completed, not their partial progress.
- An in-game chest GUI with `/progress` (ops only).
- Vanilla clients. Only the server needs the mod (plus Fabric API).

## Quick start

This assumes you already have a Fabric 26.3 server (loader 0.20.1+, Java 25).

1. **Add the mods.** Put [Fabric API](https://modrinth.com/mod/fabric-api)
   for 26.3 and the Wight jar in the server's `mods/` folder. To build the jar
   yourself:

   ```sh
   ./gradlew build
   cp build/libs/wight-1.0.0.jar /path/to/server/mods/
   ```

2. **Start the server once.** This creates `config/wight.json` with two
   placeholder teams (`red` and `blue`, using the placeholder players
   `PlayerOne` to `PlayerEight`).

3. **Set up the teams.** Edit `config/wight.json` (see [Config](#config-configwightjson)):
   - Put each player's exact Minecraft username in their team's `players` list.
     Case doesn't matter. Players who aren't on any team can still join, but
     their advancements aren't tracked or shared.
   - Give each team its own `password`. A team uses its password to log in to
     the web UI. It's stored as plain text and isn't case-sensitive, so use a
     simple word that isn't used anywhere else, and only give it to that team.

4. **Make yourself op** so you can use the commands: `op <your-name>` in the
   server console.

5. **Apply the config.** Run `/wight reload` in game or in the server
   console. If the config is invalid (missing password, no teams, broken
   JSON), the error is shown and the old config stays active. Changes to the
   `web` settings need a full restart. If the config was already invalid when
   the server started, Wight is disabled (the error is in the server log): fix
   the config and restart.

6. **Start the race.** Once everyone is ready, run `/wight start`. This starts
   the timer that is used for the finish times. The timer is paused while the
   server is locked (`/wight lock`), so lock before stopping the server between
   play sessions and unlock when the next one starts.

7. **Share the web UI.** Give each team the URL `http://<server-address>:<port>/`
   (the same address and port they use to connect in Minecraft, e.g.
   `http://play.example.com:25565/`) and their team password.

**Tip:** use a fresh world. The first time a player joins, all the progress
they already have is merged into their team's progress. If players have
already played on the world, run `/wight reset confirm` before `/wight start`.

## Config (`config/wight.json`)

```json
{
  "teams": [
    {"id": "red",  "name": "Red Team",  "color": "red",  "password": "apple", "players": ["Alice", "Bob", "Carol", "Dave"]},
    {"id": "blue", "name": "Blue Team", "color": "blue", "password": "river", "players": ["Erin", "Frank", "Grace", "Heidi"]}
  ],
  "web": {"enabled": true, "mode": "shared", "port": 8080, "downloadTextures": true},
  "namespaces": ["minecraft"],
  "shareRewards": false,
  "scoreboardTeams": true
}
```

| Key | Meaning |
|---|---|
| `teams[].players` | Player names (case-insensitive). Any number of teams and players. |
| `teams[].password` | Required. Web UI login for the team. Plain text, not case-sensitive, so keep it simple and not reused anywhere. |
| `teams[].color` | Vanilla color name: `red`, `blue`, `green`, `gold`, `aqua`, `light_purple`, ... |
| `web.mode` | `shared`: web UI on the Minecraft port. `dedicated`: own port `web.port`. |
| `web.downloadTextures` | Download the client jar from Mojang once (into `wight-cache/`) for item icons. |
| `namespaces` | Advancement namespaces that are shared and count towards 100%. Recipe advancements are never shared. |
| `shareRewards` | Also give advancement XP/loot rewards to teammates (default: only the earner). |
| `scoreboardTeams` | Create vanilla teams `wight_<id>` so names are colored in chat and tab. |

## Web UI

Open `http://<server-address>:<minecraft-port>/`, e.g. `http://play.example.com:25565/`.

Pick your team and enter its password. You see your own team in full detail
(criteria of progressive advancements like Adventuring Time). For other teams
you only see which advancements they have completed (and by whom), not how far
they are through progressive ones. The browser remembers the login.

In `shared` mode the first bytes of each new connection are checked: HTTP
requests go to the web UI, everything else goes to Minecraft untouched. This
only serves plain HTTP. If a proxy in front of the server only passes Minecraft
traffic (Velocity, BungeeCord, TCPShield and similar), use `dedicated` mode and
open `web.port`.

## Commands

All commands except the GUI ones (`/progress`, `/wight`) also work from the server console.

| Command | Who | What |
|---|---|---|
| `/progress` or `/wight` | ops | Open the progress GUI (shows every team's full progress) |
| `/wight start` | ops | Start the race timer |
| `/wight reset confirm` | ops | Clear all team progress and revoke shared advancements from every team member (offline players are reset when they join) |
| `/wight lock [message]` | ops | End the play session: pause the race timer, kick all non-ops and refuse their logins with `message` until unlocked. Survives restarts; the web UI stays up |
| `/wight unlock` | ops | Start the play session: resume the race timer and let players join again |
| `/wight reload` | ops | Reload `config/wight.json` (web settings need a restart) |

## How sharing works

- Team progress is kept in `<world>/wight/race.json` and is the source of truth.
- When a team member earns a criterion, every online teammate gets it too.
  Only the earner gets the chat announcement and (by default) the rewards.
- On a player's first join, their existing progress is merged into the team.
  On later joins their advancements are made identical to the team's, so
  catch-up, revokes and resets also apply to players who were offline.
- `/advancement revoke` on a team member revokes for the whole team.

## Development

`./gradlew build` provisions JDK 25 automatically (Gradle toolchains).

`./gradlew runTestServer` starts a dev server in `run/` with a test-only helper
mod (`src/testmod`, not part of the built jar). It serves the web files straight
from `src/main/resources/web`, and has commands for testing without a client:

- `/wtest join <name>` and `/wtest leave <name>`: mock players
- `/wtest menu <name> <slot>`: open the GUI (`-1`) or click a slot, and print its contents

The web font is [Monocraft](https://github.com/IdreesInc/Monocraft) (OFL 1.1,
see `src/main/resources/web/Monocraft-LICENSE.txt`).
