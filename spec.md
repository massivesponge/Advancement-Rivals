fabric 26.3 mod, for a 100% achievement race.
similar to @../AATool/
but runs on the server, has a browser interface

it should have 2 teams, of 4 players (just defined by setting the player gamertags for each team in some config)

those teams combine their achievments to reach 100% completion together. sharing advancements
also, this should include progressive achievements, like monsters hunted and adventuring time. (combine the monsters hunted, / biomes visited, other achievements like this)

we need to be able to visit a browser interface to view the progress of each team, and if possible this could also be in game as a GUI

the web interface should match minecraft style, and the GUI should be like an inventory / minecraft interface.

## Decisions

- Scope: advancements only (no stats / blocks categories).
- One mod, one server, both teams on it. Server-side only, vanilla clients.
- Teams: config file with player names per team (resolved to UUIDs).
- Sharing: done per criterion. When a player earns a criterion, every teammate
  gets it too, so progressive advancements (Adventuring Time, Monster Hunter,
  Two by Two, Balanced Diet, etc.) combine automatically. Teammates who were
  offline get caught up when they join. Nothing is shared across teams.
- Web UI: each team logs in with a simple plain-text team password from the
  config. A team sees its own progress in full, but for other teams only which
  advancements are completed (no partial progress on progressive ones).
  `/progress` is ops only for now. Served on the Minecraft port (e.g.
  `http://server:25565`) by detecting HTTP requests in the server's network
  pipeline. Plain HTTP only. Config fallback to a dedicated port
  (`web.mode = "shared" | "dedicated"`, `web.port`). Live updates via SSE/websocket.
- Web style: Minecraft look (pixel font, GUI-style panels). Item textures can't
  be shipped, so icons are extracted from the client jar or replaced with our own.
- In-game GUI: server-side chest GUI (e.g. Patbox `sgui`) opened via `/progress`,
  item icons with progress in lore, paged.

## Release generalisation (Advancement Rivals)

- Renamed from Wight to Advancement Rivals (mod id `advancement_rivals`, command `/rivals`).
  Old `config/wight.json` and `<world>/wight/race.json` are picked up once if the new files don't exist.
- Any number of teams, `maxTeamSize`, players can join/leave teams with commands
  (`playersChooseTeams`, `lockTeamsOnStart`); changes are written back to the config.
- Colors: vanilla names or `#RRGGBB` (nearest vanilla color for scoreboard teams).
- Privacy levels `full` / `completed` / `summary` / `hidden` for other teams and for
  spectators; own team and organizers (ops without a team, web organizer login) see everything.
  Applied to web UI, `/rivals` and chat announcements.
- The in-game chest GUI was dropped: vanilla's advancement screen already shows the
  team's shared progress, and the web UI does the rest. `/rivals` prints the standings
  in chat with a link to the web UI (`web.url`).
