# btadev

## Give this to your agent

> Read https://github.com/Kxnar/btadev/blob/main/GUIDE.md. Build btadev outside this mod checkout if needed. Use a new named test run, reproduce the issue, fix it and run the same check again. Show me the before and after evidence. Stop your game when done. Keep my Prism instance, saves and mod build files untouched.

Include the bug and the expected result. An agent with shell access can use the CLI directly. MCP exposes the same operations to a host that speaks stdio.

## Setup

1. Install [Prism Launcher](https://prismlauncher.org/) and use the [BTA instructions](https://www.betterthanadventure.net/installation-guide/) for a **modded 8.0.1** instance. Choose BTA Fabric Loader **0.18.4-bta.11** and launch it once. The [modding guide](https://forum.betterthanadventure.net/viewtopic.php?t=86) calls the modded setup Babric.
2. Install a full JDK 17 and Rust with Cargo. Linux headless mode uses OpenGL through EGL and Mesa. FFmpeg is only needed for video and contact sheets.
3. Build the toolkit separately from the project you're testing.

```sh
git clone https://github.com/Kxnar/btadev.git
cd btadev
./build.sh
export BTADEV_HOME="$PWD/dist"
export PATH="$BTADEV_HOME/bin:$PATH"
```

The executable can find the rest of its installation next to `bin/`. Keep the whole `dist/` directory together. On Windows, use Git Bash for the build. Only the Linux path has been tested with BTA.

Prism supplies the game, loader, Mixin and resource files. No game JARs or account data belong in this repository. The default Prism root is `~/.local/share/PrismLauncher` or `%APPDATA%\PrismLauncher`. Set `BTADEV_PRISM` to a different root, such as the Flatpak data directory, and `BTADEV_INSTANCE` to a folder name under `instances/` if needed. The first matching loader is used by default.

## Use it on a mod

Start in a trusted Gradle checkout with a wrapper, the Java plugin and a root `jar` task producing a BTA mod with `fabric.mod.json`. Starting the game runs the project's build. The init script adds the launch tasks only for this invocation. The launcher checks the archive task, mod ID, side and actual path loaded by Fabric before reporting success. Fabric loads the project JAR, its Fabric runtime dependencies and the separate bridge. The environment variable `BTADEV_MODS` accepts additional mod JAR paths separated by the OS path separator. Prism's installed mods are left out.

```sh
export BTADEV_RUN=chest-test
btadev start --wait
btadev teleport 0.5 7 0.5
btadev setblock 0 7 2 minecraft:block/chest_planks_oak
btadev interact 0 7 2
btadev wait screen ScreenContainer
btadev tree
btadev shot --out chest.png
btadev close
btadev stop
```

Each checkout and run name gets its own game directory. Starts reopen the same save. Use `start --fresh` or `reset` to replace that run's world and inventory. The default client world uses BTA's flat generator with grass at Y=6, creative mode, cheats, a fixed day and weather, and passive and hostile spawning disabled. For generated terrain use `start --fresh --terrain normal --seed 42`.

- `start` returns immediately. `wait ready` waits for a completed simulation tick and, on the client, a player and a rendered frame. Check the error and log paths in the reply if startup fails. `start --wait` does both.
- `start --size 1280x720` changes the framebuffer. The default is 854×480.
- `start --window` opens a visible client. The default uses a hidden, silent client. `BTADEV_RENDER=demand` skips idle world drawing when hidden.
- `BTADEV_JAR=/path/to/mod.jar btadev start --wait` checks an already built artifact. Use this with the example checkout as a launcher if the mod has a custom build. Pass runtime mods separately. Live Java replacement is off for a packaged run.
- `BTADEV_PROJECT` selects a checkout when the working directory is elsewhere. `BTADEV_DIR` replaces the absolute cache root, normally `~/.cache/btadev`.

## Dedicated server

Keep the Prism setup above for the BTA loader and bridge build. Supply your own BTA 8.0.1 server JAR. The launcher looks in the Gradle user home under `caches/fabric-loom/8.0.1/minecraft-server.jar` or uses `BTADEV_SERVER_JAR`. The mod must support the server side. The example uses client input and is client-only.

```sh
export BTADEV_SERVER_JAR=/absolute/path/to/minecraft-server.jar
export BTADEV_RUN=server-test
btadev start --server --wait
btadev state
btadev setblock 0 7 2 minecraft:stone
btadev wait block 0 7 2 minecraft:stone
btadev save
btadev stop
```

The server uses a separate save, an ephemeral loopback port and no LAN announcement. Read `server.spawn` for a starting position. State reads, block edits, console commands, events, timing, Java reload and recipe reload run on the server thread. Input, player-specific actions, assets and capture need a client. To replace the dedicated save, stop it and use `start --server --fresh`. MCP starts it with `{"action":"start","server":true}` on `mc_run`.

## MCP

Run the server from the **mod checkout** or set `BTADEV_PROJECT`. Use an absolute executable path in your host.

```json
{
  "mcpServers": {
    "btadev": {
      "command": "/path/to/btadev/dist/bin/btadev",
      "args": ["mcp"],
      "env": { "BTADEV_PROJECT": "/path/to/my-mod" }
    }
  }
}
```

Call `mc_run` with `{"action":"start","name":"repro"}`, then `mc_wait` with `{"for":"ready"}`. Use `mc_run` with `{"action":"stop"}` when finished. Disconnecting the MCP host closes its own games. A client started separately with the CLI stays open.

| Tool | What to use it for |
| --- | --- |
| `mc_run` | Start, check status, select a named run or stop it |
| `mc_state` | Player, blocks, inventory, menus, mining, redstone, entities, paths, options, keys, registries, recipes, NBT, sounds, events, timings and logs |
| `mc_tree` | Screen, slot indices, widgets, bounds, mod parts and revision |
| `mc_act` | Look, move, walk to a block, follow an entity, interact, press keys, use a screen or override settings and bindings |
| `mc_world` | BTA commands, teleport, give, setblock, seed, save, reset or select events to record |
| `mc_wait` | Conditions, screens, events, ticks, frames and clock control |
| `mc_screenshot` | PNG, frame sequences, camera poses, orbits and highlights |
| `mc_record` | Start and stop video, or record for a given duration |
| `mc_trace` | Record BTA profiler sections to a Perfetto trace |
| `mc_reload` | Replace Java, reload assets and recipes or change optional tweaks |
| `mc_batch` | Run CLI steps, assertions and test files as one call |

## Working with a running game

The CLI writes JSON to stdout and failures to stderr with a nonzero exit code. `shot` without `--out` writes PNG bytes. Use `btadev --help` and the help for each subcommand for the complete syntax.

```sh
btadev state registry block --namespace minecraft --limit 12
btadev state block 0 7 2
btadev state inventory 0 7 2
btadev state nbt 0 7 2
btadev state nearby 12
btadev state environment
btadev move forward --ticks 5
btadev look --at 0 7 2
btadev state target
btadev pause
btadev step 10
btadev resume
btadev events block,chat
btadev state sounds
btadev logs --level warn
btadev state performance
```

BTA uses names like `minecraft:block/stone` and numeric metadata. For example, `setblock 0 7 2 minecraft:block/stone` also accepts the shorthand `minecraft:stone`. Use the registry to discover the exact names in a mod. The compatibility field `uuid` holds a runtime entity ID which can change between worlds. BTA runs its single-player simulation on the client thread, so both sides refer to that world. Client reads use the current dimension. Dedicated reads use the Overworld. Point queries and edits return `not_loaded` for unavailable chunks. Walk or teleport closer and wait for the chunk before retrying. A region marks missing cells with palette index `-1`. To require specific metadata, quote the block name, for example `btadev wait block 0 7 2 'minecraft:stone[metadata=7]'`.

`pause` freezes simulation. `step 7` runs seven ticks and leaves it frozen. `wait ticks 7` also works while frozen. A condition that already matches can succeed immediately. An unmet `wait until` or a temporary tick rate while frozen returns `paused`. Use `resume` first. A condition without `--ticks` keeps checking until the request deadline. `tick rate 80 --for 100` restores the previous rate on completion or cancellation.

Read `tree` before a screen action. If a click reports `stale_screen`, read it again. Use the revision of that tree to avoid clicking a slot after a screen changes.

```sh
btadev batch 'interact 0 7 2' 'wait screen ScreenContainer' tree 'click slot 0 --revision {revision}' close
btadev test checks/lamp.btadev
```

Set `timeout_ms` on `mc_batch` or `--timeout` on `batch` or `test` for a default game request timeout per step. A step can override it with its own `--timeout`.

A `.btadev` file holds one step per line. Use `expect PATH == VALUE` on the last result, `let name = PATH` to keep a value, and `{name}` to reuse it. A failed check saves a picture and recent log warnings. See the [chest check](example/checks/chest.btadev).

## Inspect and control

```sh
btadev state mining 0 7 2
btadev state redstone 0 7 2
btadev state options fov
btadev option fov 90
btadev state keys --contains jump
btadev bind key.jump g
btadev bind reset
btadev option reset
btadev events record game_event projectile_hit
btadev events --type block_break
btadev events record none
```

- `state menu` reads the open container, its data values, carried stack and occupied slots. Use `--slot N --revision R` for one slot, including an empty one. Input replies include the current screen and a `changed` object when something changed. Inspect `broken`, `placed` and the resulting block for world actions. A local acknowledgement means BTA processed the input in single-player.
- `state navigation ID` shows a pathfinding mob's active route. Use `--limit` to shorten it. `state nbt ID` and `state nbt entity ID` both accept the numeric ID from `state nearby`. BTA has no native stuck flag or comparator output. Redstone reports per-face weak and strong signals, including wire power.
- `option list` shows supported temporary changes and bounds. `bind list` shows registered keys, conflicts and unbound actions. Use `none` to unbind. `key.use` aliases BTA's `key.interact`. Resetting the world restores previous settings. Temporary overrides stay out of the saved options file.
- Breaks and crafting are recorded automatically. Enable projectile hits and game events explicitly. BTA game events come from numeric level effects, block triggers and projectile impacts. Reuse an event cursor with `--after` in the same world. Mods can register a `btadev:events` entrypoint implementing `Consumer<BiConsumer<String, Map<String, ?>>>`. Call the supplied function with a namespaced ID and a small map of details.
- `state sounds` reports recent requests, current playback when available, subtitles and playback problems. A failed or out-of-range sound does not satisfy `wait sound`.

## Reload and inspect

- `reload java` compiles edited Java and replaces loaded method bodies. It also handles changed Mixins through the Mixin agent. Constructors and registrations that ran earlier don't run again. Restart after structural changes on JDK 17. The optional `get-jbr.sh 21` installs JetBrains Runtime under the toolkit for enhanced class redefinition.
- `reload assets example:textures/block/lamp.png` overlays edited asset bytes for BTA's texture pack reader and refreshes textures. Use `reload` for changed files or `watch` to follow additions, edits and deletions. Registry changes and switching bundled packs need a restart.
- `reload data` applies BTA recipe JSON from `src/main/resources/data/<namespace>/recipes/` or `recipe/`. Use a native BTA object or array with a `name` in an existing recipe group and a registered `type`. For a stack, BTA reads `amount` and `meta`. Check the resulting `count` and `metadata` with `state recipe minecraft:furnace/cactus_to_cactus_green`. Invalid batches leave the previous recipes in place. Deleting an override restores the original on reload. This is a development overlay. Your published mod still needs to register its recipes with BTA.
- A mod can optionally expose a `btadev:tweaks` entrypoint. The [example](example/src/main/java/example/Controls.java) uses only JDK types and BTA. Try `tweak list`, `tweak lamp:lit true` and `tweak reset lamp:lit`.
- For custom screens, a `btadev:tree` entrypoint implements `Function<Object, List<Map<String,Object>>>`. It receives the screen or null for the HUD. Return a unique string `id`, plus optional `role`, `text`, `value`, `max`, `active` and `bounds` as an integer array of x, y, width and height. `click part ID --revision R` clicks the centre.

## Pictures, recordings and timings

```sh
btadev shot --no-hud --out world.png
btadev shot --stage ui --out interface.png
btadev camera pose 3 10 -2 45 30
btadev capture --frames 30 --fixed --fps 30
btadev camera reset
btadev record walk.mp4 --seconds 3
btadev snapshot chest --update
btadev snapshot chest
btadev diff before.png after.png --out changed.png
btadev trace start
btadev wait frames 100
btadev trace stop
```

The UI pass uses black and white backgrounds. Moving elements between the two frames can leave a fringe. Fixed recording controls simulation ticks, the debug camera, overlay timers and loopback audio. Other game effects can still use wall time. `seed` affects the world's random generator. Mods with their own random sources can still vary. Video uses FFmpeg and captures OpenAL loopback when available on a hidden client.

OpenGL is the default. On Linux, set `BTADEV_RENDERER=zink` for Mesa OpenGL over Vulkan, or use `BTADEV_RENDERER=vulkan` with `BTADEV_MODS=/absolute/path/to/bta-optimisations-0.3.0.jar` for native Vulkan. The native headless path uses a private Sway compositor and requires a compatible GPU. The screenshot reply identifies the renderer and device.

`state performance` reports FPS, frame intervals and simulation timings. CPU and OpenGL GPU times appear when the corresponding measurements are available. Demand rendering samples fresh frames instead of counting idle loops. Native Vulkan does not supply OpenGL GPU timings.

## Cleanup

| Command | Effect |
| --- | --- |
| `btadev clean` | Preview optional entrypoints, hook classes, checks, snapshots and references for review |
| `btadev clean --runs-only` | Preview only cached runs belonging to this checkout |
| `btadev clean --runs-only --apply` | Remove those runs, including saves, logs and recordings, keeping project files |
| `btadev clean --apply` | Back up and remove optional hooks, unused hook sources, `.btadev` checks and `btadev-snapshots/*.png` |
| `btadev clean --apply --runs` | Do both |

Stop active runs first. Review the preview before applying, particularly classes used indirectly. Cleanup keeps files with multiple declarations, references or service registrations and skips nested projects and previous backups. A dynamically constructed class name can still evade source checks. Project files are backed up under `$BTADEV_DIR/removed`. Run data has no backup. Files explicitly written elsewhere with `--out` stay where you put them. Cleanup leaves previous builds, commits and published files untouched. Rebuild with `./gradlew clean build` before shipping. A project that only uses the CLI needs no source cleanup.

## Test the toolkit

```sh
./build.sh
cargo test --locked --manifest-path cli/Cargo.toml
python3 tests/lifecycle/fake.py
python3 tests/startup.py
python3 tests/gradle_startup.py
python3 tests/live.py
python3 tests/parity.py
python3 tests/parity.py --server
```

The lifecycle and startup suites use stand-ins. The Gradle and parity suites start real games. The last command requires a local server JAR. The live suite copies the example to a temporary directory under your cache, starts BTA via MCP, checks input and screenshots, reloads code and assets, reopens a saved world and checks the cleaned release JAR.

The CLI and MCP transport were adapted from [mcdev at 88cabe0](https://github.com/Kxnar/mcdev/tree/88cabe0d4c1ccfa3b415735aa573e8c975b2895c).
