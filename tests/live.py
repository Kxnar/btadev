#!/usr/bin/env python3
"""Runs the actual BTA client in a disposable checkout. Needs the built toolkit and a local Prism instance."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

sys.path.insert(0, str(Path(__file__).parent / "lifecycle"))
from mcp import BTADEV, Server

root = Path(__file__).resolve().parents[1]


def check(temp):
    mod = temp / "example"
    shutil.copytree(root / "example", mod, ignore=shutil.ignore_patterns("build", ".gradle", "btadev-snapshots"))
    shutil.copy(root / "prism.gradle", temp)
    env = dict(BTADEV_PROJECT=str(mod), BTADEV_HOME=str(root / "dist"), BTADEV_RENDER="demand",
               BTADEV_DIR=str(temp / "runs"), BTADEV_RUN="check", BTADEV_MODS="")
    for name in ("BTADEV_JAR", "DISPLAY", "WAYLAND_DISPLAY"):
        os.environ.pop(name, None)
    asset = mod / "src/main/resources/assets/lamp/message.txt"
    asset.parent.mkdir(parents=True, exist_ok=True)
    asset.write_bytes(b"before")

    def cli(*args, error=None):
        proc = subprocess.run([BTADEV, *args], cwd=mod, env={**os.environ, **env}, capture_output=True, text=True, timeout=240)
        if error:
            assert proc.returncode and json.loads(proc.stderr)["error"]["code"] == error, proc
            return
        assert not proc.returncode, (args, proc.stdout, proc.stderr[:4000])
        return json.loads(proc.stdout) if proc.stdout else {}

    host = Server(mod, **env)
    try:
        tools = host.request("tools/list", {})["tools"]
        assert len(tools) == 11
        assert host.call("mc_run", action="start", size="800x450")["started"]
        ready = host.call("mc_wait", **{"for": "ready", "timeout_ms": 180000})
        assert ready["client"]["ready"] and "lamp" in ready["mods"], ready
        assert host.call("mc_run", action="status")["state"] == "ready"
        cli("clean", "--runs-only", "--apply", error="busy")
        print("MCP launch, discovery, status and cleanup guard", flush=True)
        batch = host.call("mc_batch", commands=["test checks/lamp.btadev", "test checks/chest.btadev"])
        assert len(batch["steps"]) == 2
        host.call("mc_act", action="interact", pos=[0, 7, 2])
        revision = host.call("mc_tree")["revision"]
        host.call("mc_act", action="close")
        host.call("mc_act", action="interact", pos=[0, 7, 2])
        host.refused("stale_screen", "mc_act", action="click", slot=0, revision=revision)
        host.call("mc_act", action="close")
        print("Mod key, chest, slots and stale revisions", flush=True)
        start = cli("pause")["tick"]
        assert cli("step", "7")["tick"] == start + 7
        assert cli("state")["client"]["tick"] == start + 7
        frame = host.picture(stage="world")
        assert frame[:8] == b"\x89PNG\r\n\x1a\n" and int.from_bytes(frame[16:20], "big") == 800
        assert cli("shot", "--crop", "10", "10", "120", "80", "--out", str(temp / "crop.png"))["height"] == 80
        cli("trace", "start")
        cli("step", "3")
        assert Path(cli("trace", "stop")["file"]).is_file()
        cli("resume")
        print("Exact steps, frame capture, crop and trace", flush=True)
        source = mod / "src/main/java/example/Lamp.java"
        source.write_text(source.read_text().replace("Blocks.GLOWSTONE", "Blocks.BASALT"))
        assert "example.Lamp" in host.call("mc_reload", action="java")["replaced"]
        cli("tweak", "lamp:lit", "true")
        assert cli("state", "block", "0", "7", "2")["id"] == "minecraft:block/basalt"
        asset.write_bytes(b"after")
        assert host.call("mc_reload", action="assets", id="lamp:message.txt")["reloaded"]
        assert cli("state", "resource", "lamp:message.txt")["bytes"] == 5
        print("Live class and asset replacement", flush=True)
        cli("reset")
        assert cli("state", "block", "0", "7", "2")["id"] == "minecraft:block/air"
        cli("setblock", "0", "7", "2", "minecraft:stone")
        host.call("mc_run", action="stop")
        cli("start", "--wait")
        assert cli("state", "block", "0", "7", "2")["id"] == "minecraft:block/stone"
        cli("stop")
        print("In-process reset, clean shutdown and persistence", flush=True)
        result = cli("clean", "--runs-only", "--apply")
        assert result["runs"] and all(not Path(p).exists() for p in result["runs"])
        assert (mod / "checks/lamp.btadev").exists()
        innocent = mod / "snapshots/user.png"
        innocent.parent.mkdir()
        innocent.write_bytes(b"preserve")
        assert cli("clean")["applied"] is False
        removed = cli("clean", "--apply")
        assert (Path(removed["backup"]) / "checks/lamp.btadev").exists()
        assert innocent.read_bytes() == b"preserve" and source.exists()
        assert not cli("clean")["files"]
        wrapper = "gradlew.bat" if os.name == "nt" else "gradlew"
        subprocess.run([str(mod / wrapper), "--no-daemon", "--quiet", "clean", "build"], cwd=mod, check=True)
        jar = next((mod / "build/libs").glob("*.jar"))
        with zipfile.ZipFile(jar) as archive:
            assert "example/mixin/LampKey.class" in archive.namelist()
            assert "example/Controls.class" not in archive.namelist()
            assert b"btadev" not in archive.read("fabric.mod.json")
            assert not any(name.startswith("dev/btadev/") for name in archive.namelist())
        print("Run-only cleanup, backups, unrelated files and rebuilt release JAR", flush=True)
        env["BTADEV_JAR"] = str(jar)
        data = cli("start", "--wait", "--fresh", "--terrain", "normal", "--seed", "42")
        assert "lamp" in data["ready"]["mods"]
        assert cli("state", "environment")["seed"] == 42
        assert not cli("tweak", "list")["tweaks"]
        cli("reload", "java", error="restart_required")
        cli("stop")
        cli("clean", "--runs-only", "--apply")
        print("Cleaned packaged mod on seeded normal terrain", flush=True)
    finally:
        host.disconnect()
        subprocess.run([BTADEV, "stop"], cwd=mod, env={**os.environ, **env}, capture_output=True, timeout=40)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(dir=Path.home() / ".cache", prefix="btadev-") as tmp:
        check(Path(tmp))
