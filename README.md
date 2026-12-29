# btadev

Simple, lightweight tooling for agent-driven [Better than Adventure!](https://www.betterthanadventure.net/) mod development.

This is [mcdev](https://github.com/Kxnar/mcdev) for BTA 8.0.1. Your agent can launch a client or [dedicated server](GUIDE.md#dedicated-server), inspect a private test world, change Java and recipes while the game is running and rerun the same checks.

[Give this to your agent](GUIDE.md#give-this-to-your-agent) · [MCP setup](GUIDE.md#mcp) · [Example mod](example/)

## Try it

You'll need Rust, JDK 17 and a modded BTA 8.0.1 instance in Prism Launcher with BTA Fabric Loader 0.18.4-bta.11. [Setup details](GUIDE.md#setup)

```sh
./build.sh
export PATH="$PWD/dist/bin:$PATH"
cd example
btadev start --wait
btadev test checks/lamp.btadev checks/chest.btadev
btadev stop
btadev clean --runs-only --apply
```

The example lets you switch stone to glowstone by pressing **L** while looking at it. [The test](example/checks/lamp.btadev) presses the key twice and checks the block both times.

## Clean up

The bridge loads only for the development run. You don't need to edit your mod's build or put anything in your Prism mods folder.

`btadev clean` previews optional test hooks, checks and snapshots. `btadev clean --apply` backs them up and removes them. Use [run-only cleanup](GUIDE.md#cleanup) to keep everything in your checkout.

Tested on Linux with OpenGL. Windows support is unverified.
