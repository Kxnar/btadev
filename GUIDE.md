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

Start in a trusted Gradle checkout with a wrapper, the Java plugin and a root `jar` task producing a BTA mod with `fabric.mod.json`. Starting the game runs the project's build. The init script adds a development task only for this invocation. Fabric loads the project JAR, its Fabric runtime dependencies and the separate bridge. The environment variable `BTADEV_MODS` accepts additional mod JAR paths separated by the OS path separator. Prism's installed mods are left out.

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

Each checkout and run name gets its own game directory. Starts reopen the same save. Use `start --fresh` or `reset` to replace that run's world and inventory. The default world uses BTA's flat generator with grass at Y=6, creative mode, cheats, a fixed day and weather, and passive and hostile spawning disabled. For generated terrain use `start --fresh --terrain normal --seed 42`.

- `start` returns immediately. `wait ready` waits for a player and a rendered frame. `start --wait` does both.
- `start --size 1280x720` changes the framebuffer. The default is 854×480.
- `start --window` opens a visible client. The default uses a hidden, silent client. `BTADEV_RENDER=demand` skips idle world drawing when hidden.
- `BTADEV_JAR=/path/to/mod.jar btadev start --wait` checks an already built artifact. Use this with the example checkout as a launcher if the mod has a custom build. Pass runtime mods separately. Live Java replacement is off for a packaged run.
- `BTADEV_PROJECT` selects a checkout when the working directory is elsewhere. `BTADEV_DIR` replaces the absolute cache root, normally `~/.cache/btadev`.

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

Call `mc_run` with `{"action":"start","name":"repro"}`, then `mc_wait` with `{"for":"ready"}`. Use `mc_run` with `{"action":"stop"}` when finished. Disconnecting the MCP host closes its own clients. A client started separately with the CLI stays open.

| Tool | What to use it for |
| --- | --- |
| `mc_run` | Start, check status, select a named run or stop it |
| `mc_state` | Player, target, block, inventory, nearby entities, environment, NBT, registries, sounds, events, timings and logs |
| `mc_tree` | Screen, slot indices, widgets, bounds, mod parts and revision |
| `mc_act` | Look, move, walk to a block, follow an entity, interact, press keys or click the screen |
| `mc_world` | BTA commands, teleport, give, setblock, seed, save or reset |
| `mc_wait` | Conditions, screens, events, ticks, frames and clock control |
| `mc_screenshot` | PNG, frame sequences, camera poses, orbits and highlights |
| `mc_record` | Start and stop video, or record for a given duration |
| `mc_trace` | Record BTA profiler sections to a Perfetto trace |
| `mc_reload` | Replace Java, reload assets or change optional tweaks |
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

BTA uses names like `minecraft:block/stone` and numeric metadata. For example, `setblock 0 7 2 minecraft:block/stone` also accepts the shorthand `minecraft:stone`. Use the registry to discover the exact names in a mod. The compatibility field `uuid` holds a runtime entity ID which can change between worlds. BTA runs its single-player simulation on the client thread, so both sides refer to that world. Only the loaded dimension is available.

Read `tree` before a screen action. If a click reports `stale_screen`, read it again. Use the revision of that tree to avoid clicking a slot after a screen changes.

```sh
btadev batch 'interact 0 7 2' 'wait screen ScreenContainer' tree 'click slot 0 --revision {revision}' close
btadev test checks/lamp.btadev
```

A `.btadev` file holds one step per line. Use `expect PATH == VALUE` on the last result, `let name = PATH` to keep a value, and `{name}` to reuse it. A failed check saves a picture and recent log warnings. See the [chest check](example/checks/chest.btadev).

## Reload and inspect

- `reload java` compiles edited Java and replaces loaded method bodies. It also handles changed Mixins through the Mixin agent. Constructors and registrations that ran earlier don't run again. Restart after structural changes on JDK 17. The optional `get-jbr.sh 21` installs JetBrains Runtime under the toolkit for enhanced class redefinition.
- `reload assets example:textures/block/lamp.png` overlays edited asset bytes for BTA's texture pack reader and refreshes textures. Use `reload` for changed files or `watch` to follow edits. Rebuild and restart for new files, recipes, registries and bundled packs.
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

The UI pass uses black and white backgrounds. Moving elements between the two frames can leave a fringe. Fixed recording controls simulation ticks, while audio and real-time effects use wall time. `seed` affects the world's random generator. Mods with their own random sources can still vary. Video uses FFmpeg and captures OpenAL loopback when available on a hidden client.

This port targets the regular BTA 8.0.1 **OpenGL client**. Dedicated servers and Vulkan rendering are outside its current scope. BTA Optimisations is launched with its per-process OpenGL override. The original mcdev CLI and MCP transport were adapted from [mcdev at 88cabe0](https://github.com/Kxnar/mcdev/tree/88cabe0d4c1ccfa3b415735aa573e8c975b2895c).

## Cleanup

| Command | Effect |
| --- | --- |
| `btadev clean` | Preview optional entrypoints, hook classes, checks, snapshots and references for review |
| `btadev clean --runs-only` | Preview only cached runs belonging to this checkout |
| `btadev clean --runs-only --apply` | Remove those runs, including saves, logs and recordings, keeping project files |
| `btadev clean --apply` | Back up and remove optional hooks, unused hook sources, `.btadev` checks and `btadev-snapshots/*.png` |
| `btadev clean --apply --runs` | Do both |

Stop active runs first. Review the preview before applying, particularly classes used indirectly. Project files are backed up under `$BTADEV_DIR/removed`. Run data has no backup. Files explicitly written elsewhere with `--out` stay where you put them. Cleanup leaves previous builds, commits and published files untouched. Rebuild with `./gradlew clean build` before shipping. A project that only uses the CLI needs no source cleanup.

## Test the toolkit

```sh
./build.sh
cargo test --locked --manifest-path cli/Cargo.toml
python3 tests/lifecycle/fake.py
python3 tests/live.py
```

The lifecycle suite uses stand-ins. The live suite copies the example to a temporary directory under your cache, starts BTA via MCP, checks input and screenshots, reloads code and assets, reopens a saved world and checks the cleaned release JAR.
