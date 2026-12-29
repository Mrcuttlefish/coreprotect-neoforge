# CoreProtect for NeoForge 1.21.1 (unofficial)

A modified version of [CoreProtect](https://github.com/PlayPro/CoreProtect) for modded servers. It logs who changed what and rolls it back, with the same `/co` commands. It is not made or supported by CoreProtect's authors; report problems to this fork.

Players need nothing installed. Staff can add an optional [client addon](#client-addon) to search the logs, see them in the world and roll back from a screen.

## Install

Each [release](https://github.com/Mrcuttlefish/coreprotect-neoforge/releases) from 1.2.0 on has two jars:

| Jar | Where it goes | |
| --- | --- | --- |
| `coreprotect-neoforge-1.21.1-….jar` | The server's `mods` folder | Required. Does all the logging and works alone. |
| `coreprotect-client-1.21.1-….jar` | The `mods` folder of a staff member's own game | Optional. Adds the [log screen](#client-addon). |

1. Put the server jar in place and start the server. When updating, delete the old jar first; the history is kept.
2. Adjust `config/coreprotect_neoforge-common.toml` if you like.

### Database

| `database-type` | |
| --- | --- |
| `duckdb` (default) | One file, `<world>/coreprotect/database.duckdb`. No setup, and by far the smallest. |
| `sqlite` | One file. Used automatically if DuckDB cannot run on the machine. |
| `mysql` | Your own MySQL or MariaDB server. |

Measured with 3 million typical rows on a 2-core machine:

| | Size | Writing | Inspect a block | Radius 10, one day |
| --- | --- | --- | --- | --- |
| DuckDB | 30 MB | 172,000 rows/s | 4 ms | 1 ms |
| SQLite | 323 MB | 83,000 rows/s | 0.1 ms | 23 ms |
| MariaDB | 468 MB | 70,000 rows/s | 0.4 ms | 17 ms |

DuckDB has no index, so inspecting a single block takes longer as the history grows. Lookups never run on the server thread.

The mod contains DuckDB for 64-bit Intel/AMD Linux. On other systems it downloads the matching build (15 to 25 MB, checksum verified) from Maven Central on first start.

`/co migrate-db <duckdb|sqlite|mysql>` in the server console copies the whole history to another database and switches to it while the server keeps running. The target must be empty. Upgrading from version 1.0.0 copies an existing SQLite history to DuckDB on the first start.

If you use MySQL/MariaDB, give it its own database or keep the default `cpneo_` prefix. The table layout differs from the Paper plugin's: **do not point it at a Paper server's CoreProtect tables.**

It can only know about changes made after it was installed. Machines placed before that show up as, for example, `#create:mechanical_drill` instead of a player.

## Commands

| Command | |
| --- | --- |
| `/co i` | Inspector. Left-click: who placed, broke or edited this block. Right-click: who used it and moved its items, or what used to be next to it. Sneak and right-click: what machines moved. |
| `/co l <params>`, `/co l <page>`, `/co near` | Look things up. Click a location to teleport. |
| `/co rb <params>`, `/co rs <params>`, `/co undo` | Roll back, restore, undo the last one. |
| `/co rb ... #preview`, then `/co apply` or `/co cancel` | Show the result to you alone first. |
| `/co purge t:30d [#optimize]` | Delete old data. |
| `/co migrate-db <type>` | Switch databases and keep the history (console only). |
| `/co status`, `/co reload` | |

| Parameter | Examples |
| --- | --- |
| `u:` | `u:Steve`, `u:#creeper`, `u:#create:mechanical_drill` |
| `t:` | `t:2h`, `t:5d12h`, `t:1h-2h` |
| `r:` | `r:10`, `r:20x5x20`, `r:#global`, `r:#world_nether`, `r:#ship` (the ship you look at or stand on) |
| `a:` | `block` `modify` `click` `container` `automation` `inventory` `item` `curio` `kill` `spawn` `entity` `chat` `command` `sign` `session`; `+`/`-` as in the Paper plugin |
| `i:` `e:` | `i:chest`, `i:create:shaft`, `i:create:*`, `e:minecraft:dirt` |

### Permissions

Permissions are the Paper plugin's: `coreprotect.inspect`, `.lookup`, `.rollback`, `.restore`, `.teleport`, `.purge`, `.reload`, `.status`, `.help`. Operators (level 3+) have all of them.

Whoever has `coreprotect.lookup` may look up everything. Set one of these to false to take a kind away: `coreprotect.lookup.block`, `.chat`, `.click`, `.command`, `.container` (also covers machines), `.inventory`, `.item`, `.kill`, `.near`, `.session`, `.sign`, `.spawn`. Asking for a denied kind is refused, and a general lookup leaves it out. As in the Paper plugin, they do not affect the inspector or rollbacks, which have their own permissions.

LuckPerms is asked directly, so this also works with its NeoForge permission handler switched off. **On 1.21.1 use LuckPerms 5.4.150**: 5.4.140, the newest one listed for this version, [kicks every player](https://github.com/LuckPerms/LuckPerms/issues/4235) with "Invalid player data", with or without this mod.

## Client addon

The client jar goes in a player's own game, not on the server. It is optional for everyone: players without it can join, and it does nothing on servers that do not run this mod (1.2.0 or newer).

| | |
| --- | --- |
| Alt + L, or `/cogui` | Opens the logs: search by player, time, radius, type and kind of event. |
| Alt + I | Shows the history of the block you look at. |
| Show in world | Outlines the newest 1000 results through walls: green for added, red for removed, yellow for edited, blue for anything else. Look at one to see what happened there. Works on Create Aeronautics ships. |
| Preview, Roll back, Restore, Undo | The same as the commands, for everything the search found. They need a search with a time and a radius, and ask before changing anything. |

The keys can be changed under Options, Controls.

**The addon gives nobody more access.** The server checks the permissions above on every request, whatever the client claims, and never sends data that the player may not look up. Buttons for missing permissions are hidden, and results disappear from the screen within seconds when the permission is taken away. Rollbacks and teleports made from the GUI appear in the server log and in `a:command`, like typed commands.

## How it covers mods it has never heard of

* **Blocks:** hooked in the one method that every block change in a loaded chunk passes through. The full block state and all block entity data are saved.
* **Items:** a block's storage is compared before and after each action a player takes, and so is any open menu. This works for anything that exposes a vanilla container or a NeoForge item handler, and falls back to the menu's slots.
* **Who did it:** the mod keeps track of what the server is working on: a player's packet (vanilla or any mod's), a machine, an entity, a fluid. Machines, TNT, projectiles and contraptions remember which player they belong to and are logged as `Steve (create:deployer)`.

Mods with extra handling:

* **Create:** contraptions and pistons move blocks rather than break them, so moving is not logged as damage. What drills, saws, deployers and other machines destroy or place is.
* **Create Aeronautics / Sable:** each ship has its own history in its own coordinates. It follows blocks from the ground onto a ship, when a ship splits, and back to the ground, turned or not. A ship that was completely destroyed is recreated where it was.
* **Sophisticated Backpacks:** the contents are saved with the broken backpack. A rollback restores them and takes the same items out of the stolen one, which would otherwise stay linked to the original.
* **Curios:** items put on and taken off are logged, and inventory rollbacks look in Curios slots too.

## Automation

Items that hoppers, funnels, chutes, pipes and other machines move in or out of storage are logged to whoever placed the machine: `Steve (hopper) removed x40 diamond`.

* Moves are added up per machine and written every 5 minutes (`automation-interval`), or at once when someone runs a lookup or a rollback. A farm costs a few rows per interval however fast it runs, and items that only pass through cost none.
* They are kept apart from what players do by hand: use `a:automation`, or sneak and right-click with the inspector.
* **A rollback leaves them alone unless you add `a:automation`**, and tells you how many it skipped. Otherwise rolling back a griefer would also reverse every farm in range and duplicate its output.
* Blocks that work on their own contents (furnaces, basins and the like) and hoppers themselves are not treated as storage.
* Storage with more than 128 slots, such as big vaults, is compared every few seconds instead of on every move. If several players' machines share one, those moves are logged as `#automation`.
* Turning `automation` on needs a restart to pick up machines that are already running.

## Performance

Measured on the Modded Hollow 1.0.11 server (about 215 mods, 2 cores); a tick has 50 ms:

| | Logging off | Logging on | Plus automation |
| --- | --- | --- | --- |
| Idle | 3.5 ms | 3.4 ms | 3.3 ms |
| 1500 busy hoppers | 3.3 ms | 3.4 ms | 3.7 ms |
| 500 busy Create chutes | 8.5 ms | 8.7 ms | 8.6 ms |
| 400 cows | 15.1 ms | 15.7 ms | 16.4 ms |
| 100 TNT at once, worst tick | 417 ms | 502 ms | |

Differences under about 1 ms are within the noise of the measurement. All database work happens on a separate low-priority thread.

## Limits

* Blocks carried off *as* a contraption are noted ("set 40 blocks in motion"), not rolled back.
* If a ship was split in two, its missing blocks can be restored, but the halves stay separate ships.
* Things a mod stores outside the block or item cannot be brought back by restoring the block: a broken waystone returns under a new id and has to be activated again, and networked storage such as AE2 comes back per drive, not per network.
* Items that a machine takes from an item entity, a contraption or a moving train are not logged.
* A rollback restores what was destroyed even if the drops were picked up. Use `a:inventory` as well to take the loot back from a player who is online.
* If something else was built in a spot since, it is left alone. `#force` overwrites it.
* Not included from the Paper plugin: ClickHouse, WorldEdit selections (`r:#we`; edits themselves are logged), `f:` filters and the developer API.

## How this differs from the original

This repository started as a fork of [PlayPro/CoreProtect](https://github.com/PlayPro/CoreProtect) at commit `060d4da` and is now a NeoForge mod only. The Paper/Bukkit plugin, its documentation and its build files were removed; they are still in the git history.

* **Kept from CoreProtect:** the translations in `lang/`, and the language, text and time-parsing classes in `net.coreprotect.language`, `net.coreprotect.utility` and `net.coreprotect.command.parser`. Their only change is that they no longer use Bukkit's `ChatColor`; `StringUtils` was reduced to the one method they need.
* **New:** everything in `net.coreprotect.neoforge`, the client addon in `client`, the packets the two share in `protocol`, and the tests in `src/itest`.

CoreProtect is by Intelli and its contributors. This version is not a product of theirs and carries a different name for that reason. The licence is the same: [Artistic License 2.0](LICENSE). Bundled database drivers: DuckDB JDBC (MIT), SQLite JDBC (Apache 2.0) and MariaDB Connector/J (LGPL 2.1).

## Building

`./gradlew build` with Java 21. The server mod is in `build/libs`, the client addon in `client/build/libs`.

## Releasing

1. Set `mod_version` in `gradle.properties` and push it.
2. On the [new release page](https://github.com/Mrcuttlefish/coreprotect-neoforge/releases/new), enter the same version as a new tag, `v1.2.0`, write the notes and publish.

GitHub then builds the server and client jars and adds both to the release within a few minutes. The run fails if either is missing or the tag does not match `mod_version`. Pushing an annotated tag works too: its message becomes the title and notes.

## Testing

`src/itest` is a second mod that joins two fake players, griefs a real server in every way described above, rolls it back and checks the result, including every storage block of every installed mod. It also sends the client addon's packets by hand, the way a modified client could, and checks that permissions hold.

1. `./gradlew build itestJar`
2. Put both jars from `build/libs` and the mods you want to test in the `mods` folder of a **throwaway** NeoForge server with `level-type=minecraft\:flat` and `online-mode=false`, without LuckPerms (it needs real logins).
3. Start it. Results are printed as `[ITEST]` lines and the server stops by itself. Start it again with `ITEST_PHASE=2` set to check what survives a restart.

`ITEST_BENCH=1` adds the lag benchmark, `ITEST_STORAGE=1` the database comparison, `ITEST_ONLY=<part of a name>` runs only matching scenarios.
