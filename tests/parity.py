#!/usr/bin/env python3
"""Integration regressions for both game sides, with private saves and the real MCP transport."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

import reads
import settings

sys.path.insert(0, str(Path(__file__).parent / "lifecycle"))
from mcp import Server

ROOT = Path(__file__).resolve().parents[1]
POS = [0, 7, 2]


def regression(host, mod, dedicated):
    def state(target, **args):
        return host.call("mc_state", target=target, **args)

    def world(action, **args):
        return host.call("mc_world", action=action, **args)

    def wait(condition, **args):
        return host.call("mc_wait", **{"for": condition}, **args)

    def act(action, **args):
        return host.call("mc_act", action=action, **args)

    host.call("mc_run", action="start", server=dedicated)
    ready = wait("ready", timeout_ms=180000)
    side = "server" if dedicated else "client"
    assert ready["kind"] == side and ready[side]["tick"] > 0, ready
    assert ("serverprobe" if dedicated else "lamp") in ready["mods"]
    if dedicated:
        host.refused("no_client", "mc_tree")
        host.refused("not_loaded", "mc_state", target="block", pos=[2048, 7, 0])
        assert state("registry", registry="block", id="stone")["side"] == side
        assert world("command", command="time set 6000")["result"] == 1
        assert state("environment")["seed"] == 0
        assert host.call("mc_reload", action="changed")["assets"]["skipped"] == "no_client"
    else:
        reads.check(host)
        print("Chunk residency, metadata, registry and tags", flush=True)
        settings.check(host)
        print("Temporary options, keys, conflicts and reset", flush=True)
        # Fabric puts the launch JAR ahead of loose compiler output. Edit before the first call to Lamp.
        source = mod / "src/main/java/example/Lamp.java"
        code = source.read_text()
        if ready["java_reload"] == "any change":
            code = code.replace("Blocks.GLOWSTONE", "variant()").rstrip()[:-1]
            code += "    static Block<?> variant() { return Blocks.BASALT; }\n}\n"
        else:
            code = code.replace("Blocks.GLOWSTONE", "Blocks.BASALT")
        source.write_text(code)
        assert "example.Lamp" in host.call("mc_reload", action="java")["replaced"]
        world("setblock", pos=POS, block="stone")
        host.call("mc_reload", action="tweak_set", id="lamp:lit", value=True)
        assert state("block", pos=POS)["id"] == "minecraft:block/basalt"
        host.call("mc_reload", action="tweak_reset", id="lamp:lit")
        print("Java replacement before first class use", flush=True)
    world("setblock", pos=POS, block="chest")
    host.call("mc_trace", action="start")
    for tool, params in [
        ("mc_world", dict(action="setblock", pos=POS, block="stone", item="diamond")),
        ("mc_act", dict(action="look")),
        ("mc_act", dict(action="look", pos=POS, yaw=144, pitch=-20)),
        ("mc_act", dict(action="interact")),
        ("mc_state", dict(target="inventory", uuid="missing")),
        ("mc_trace", {}),
        ("mc_act", dict(action="key", key="x", ticks=0)),
        ("mc_state", dict(target="summary", pos=POS)),
    ]:
        if dedicated and tool == "mc_act" and "ticks" in params:
            continue
        host.refused("bad_request", tool, **params)
    assert state("inventory", pos=POS)["size"] == 27
    assert Path(host.call("mc_trace", action="stop")["file"]).is_file()
    print("Invalid operations preserved the chest and trace", flush=True)
    before = wait("pause")["tick"]
    for result in ("..", "1..x", "10..2", "1..2..3"):
        host.refused("bad_request", "mc_wait", **{"for": "until", "command": "time set 100", "result": result})
    host.refused("paused", "mc_wait", **{"for": "until", "command": "if block 0 7 2 air", "ticks": 3})
    host.refused("paused", "mc_wait", **{"for": "tick_rate", "rate": 50, "ticks": 3})
    assert state("summary")[side]["tick"] == before
    assert wait("step", ticks=7)["tick"] == before + 7
    assert wait("ticks", ticks=3)["tick"] == before + 10
    wait("resume")
    assert wait("tick_rate", rate=80, ticks=20)["ran"] == 20
    assert state("performance")["server"]["target_ticks_per_second"] == 20
    host.refused("not_met", "mc_wait", **{"for": "until", "command": "if block 0 7 2 air", "ticks": 3})
    print("Frozen waits, exact steps, bounded probes and rate restoration", flush=True)
    world("setblock", pos=POS, block="block_redstone")
    faces = state("redstone", pos=POS)["faces"]
    assert len(faces) == 6 and faces["east"]["given"]["strong"] == 15, faces
    assert state("redstone", pos=[1, 7, 2])["faces"]["west"]["received"] == faces["east"]["given"]
    world("setblock", pos=POS, block="air")
    host.refused("not_recorded", "mc_wait", **{"for": "event", "event": "game_event"})
    assert world("events", events=["game_event", "projectile_hit"])["recording"] == ["game_event", "projectile_hit"]
    assert state("events", id="block")["events"]
    assert world("events", events=[])["recording"] == []
    recipe_id = "minecraft:furnace/cactus_to_cactus_green"
    recipe = state("recipe", id=recipe_id)
    path = mod / "src/main/resources/data/lamp/recipes/probe.json"
    path.parent.mkdir(parents=True)
    path.write_text(json.dumps(dict(name=recipe_id, type="minecraft:smelting",
                                    input={"stack": {"id": "minecraft:block/cactus"}},
                                    output={"id": "minecraft:item/dye", "meta": 6, "amount": 3})))
    host.call("mc_reload", action="data")
    changed = state("recipe", id=recipe_id)
    assert changed["output"]["metadata"] == 6 and changed["output"]["count"] == 3, changed
    path.write_text("{")
    host.refused("invalid_resource", "mc_reload", action="data")
    assert state("recipe", id=recipe_id) == changed
    path.unlink()
    host.call("mc_reload", action="data")
    assert state("recipe", id=recipe_id) == recipe
    print("Redstone, event recording and transactional recipe updates", flush=True)
    if dedicated:
        world("setblock", pos=POS, block="stone[metadata=7]")
        world("save")
        host.call("mc_run", action="stop")
        host.call("mc_run", action="start", server=True)
        wait("ready", timeout_ms=180000)
        assert state("block", pos=POS)["state"] == "minecraft:block/stone[metadata=7]"
        print("Dedicated save, stop and reopen", flush=True)
        return
    asset = mod / "src/main/resources/assets/lamp/added.txt"
    asset.parent.mkdir(parents=True, exist_ok=True)
    asset.write_text("first")
    host.call("mc_reload", action="assets")
    left = state("resource", id="lamp:added.txt")
    stamp = asset.stat()
    asset.write_text("other")
    os.utime(asset, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))
    host.call("mc_reload", action="assets")
    assert left["sha256"] != state("resource", id="lamp:added.txt")["sha256"]
    asset.unlink()
    host.call("mc_reload", action="assets")
    host.refused("not_found", "mc_state", target="resource", id="lamp:added.txt")
    print("New assets, same-mtime edits and deletions", flush=True)
    host.refused("empty_hand", "mc_act", action="place", pos=POS)
    world("command", command="gamemode survival")
    world("setblock", pos=POS, block="dirt")
    mining = state("mining", pos=POS)
    assert mining["possible"] and mining["ticks"] > 0, mining
    assert act("dig", pos=POS)["broken"]
    assert state("block", pos=POS)["id"].endswith("/air")
    assert state("events", id="block_break")["events"]
    print("Survival mining and empty hand placement", flush=True)
    world("reset")
    wait("frames", frames=25)
    world("give", item="stone", count=12)
    world("setblock", pos=POS, block="chest")
    act("interact", pos=POS)
    revision = host.call("mc_tree")["revision"]
    assert state("menu", slot=54, revision=revision)["slots"][0]["item"]["count"] == 12
    host.refused("not_found", "mc_act", action="drag", slot=54, to_slot=9000, revision=revision)
    assert not state("menu")["carried"]
    act("drag", slot=54, to_slot=0, revision=revision)
    assert state("inventory", pos=POS)["items"][0]["item"]["count"] == 12
    act("close")
    selected = state("player")["selected_slot"]
    host.refused("stale_screen", "mc_act", action="scroll", slot=0, amount=1, revision=revision)
    assert state("player")["selected_slot"] == selected
    print("Menu contents, drag and stale scroll", flush=True)
    sounds = state("sounds")
    assert "recent" in sounds and "subtitles" in sounds and ("playing" in sounds or "playing_unknown" in sounds)
    performance = state("performance")["client"]
    assert performance["fps"] > 0 and "frame_ms" in performance and "cpu_ms" in performance
    if shutil.which("ffprobe") and shutil.which("ffmpeg"):
        video = mod / "clip.mp4"
        host.call("mc_record", action="record", out=str(video), fixed=True, seconds=0.2, fps=20, crop=[0, 0, 100, 100])
        info = subprocess.check_output(["ffprobe", "-v", "error", "-show_streams", "-of", "json", video])
        stream = next(s for s in json.loads(info)["streams"] if s["codec_type"] == "video")
        assert int(stream["nb_frames"]) == 4 and float(stream["duration"]) == 0.2, stream
        print("Four frames in 0.200 seconds", flush=True)


def check(temp, dedicated):
    mod = temp / "example"
    shutil.copytree(ROOT / "example", mod, ignore=shutil.ignore_patterns("build", ".gradle"))
    shutil.copy(ROOT / "prism.gradle", temp)
    if dedicated:
        shutil.rmtree(mod / "src/main/java")
        (mod / "src/main/resources/lamp.mixins.json").unlink()
        (mod / "src/main/resources/fabric.mod.json").write_text(json.dumps(
            dict(schemaVersion=1, id="serverprobe", version="1.0.0", environment="server")))
    for k in ("DISPLAY", "WAYLAND_DISPLAY", "BTADEV_JAR"):
        os.environ.pop(k, None)
    host = Server(mod, BTADEV_PROJECT=str(mod), BTADEV_HOME=str(ROOT / "dist"), BTADEV_RENDER="demand",
                  BTADEV_DIR=str(temp / "r"), BTADEV_RUN="suite", BTADEV_HEADLESS="1")
    try:
        regression(host, mod, dedicated)
    finally:
        try:
            host.call("mc_run", action="stop")
        finally:
            host.disconnect()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--server", action="store_true")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(dir=Path.home() / ".cache", prefix="btadev-suite-") as tmp:
        check(Path(tmp), args.server)
