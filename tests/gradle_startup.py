#!/usr/bin/env python3
"""Exercise real Gradle outputs and the first client ticks with a built toolkit on Linux."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
home = root / "dist"


def check(temp):
    project = temp / "example"
    shutil.copytree(root / "example", project, ignore=shutil.ignore_patterns("build", ".gradle"))
    shutil.copy(root / "prism.gradle", temp)
    env = {k: v for k, v in os.environ.items() if not k.startswith("BTADEV_") or k in ("BTADEV_INSTANCE", "BTADEV_PRISM")}
    for key in ("DISPLAY", "WAYLAND_DISPLAY"):
        env.pop(key, None)
    env.update(BTADEV_HOME=str(home), BTADEV_DIR=str(temp / "r"), BTADEV_HEADLESS="1", BTADEV_JBR="0")

    def append(path, text):
        file = project / path
        file.parent.mkdir(parents=True, exist_ok=True)
        with file.open("a") as out:
            out.write("\n" + text + "\n")

    append("settings.gradle", "include 'plain', 'other'")
    for module in ("plain", "other"):
        append(f"{module}/build.gradle", "plugins { id 'java' }")
    append("other/src/main/resources/fabric.mod.json", '{"schemaVersion":1,"id":"other","version":"1.0.0"}')
    append("plain/src/main/java/dep/Helper.java", "package dep; public class Helper { public static void test() {} }")
    mixin = project / "src/main/java/example/mixin/LampKey.java"
    source = mixin.read_text()
    assert "var game =" in source
    mixin.write_text(source.replace("var game =", "dep.Helper.test(); var game ="))
    append("build.gradle", """
dependencies {
    implementation project(':plain')
    runtimeOnly project(':other')
    runtimeOnly files(btadevGame.client, btadevGame.loader)
}
jar {
    archiveFileName = 'custom.jar'
    enabled = !project.hasProperty('disabled')
    onlyIf { !project.hasProperty('skip') }
}
""")

    def cli(*args):
        result = subprocess.run([home / "bin/btadev", *args], cwd=project, env=env,
                                capture_output=True, text=True, timeout=240)
        assert result.returncode == 0, result.stderr
        return json.loads(result.stdout)

    try:
        ready = cli("start", "--wait")["ready"]
        assert {"lamp", "other"} <= set(ready["mods"]), ready
        tick = cli("pause")["tick"]
        assert cli("step", "3")["tick"] == tick + 3
    finally:
        subprocess.run([home / "bin/btadev", "stop"], cwd=project, env=env, timeout=40)

    # A mod can be present in Fabric's list and crash as soon as its first gameplay tick runs.
    normal = mixin.read_text()
    hook = "var game = (Minecraft) (Object) this;"
    assert hook in normal
    mixin.write_text(normal.replace(hook, hook + """
        if (game.currentWorld != null) throw new IllegalStateException("btadev-tick-one");"""))
    try:
        crash = subprocess.run([home / "bin/btadev", "start", "--wait"], cwd=project, env=env,
                               capture_output=True, text=True, timeout=180)
        assert crash.returncode and json.loads(crash.stderr)["error"]["code"] == "startup_failed", crash
        assert "btadev-tick-one" in crash.stderr, crash.stderr
    finally:
        mixin.write_text(normal)
        subprocess.run([home / "bin/btadev", "stop"], cwd=project, env=env, capture_output=True, timeout=40)

    def refuse(option, reason):
        result = subprocess.run(["./gradlew", "--offline", "--no-daemon", "--no-configuration-cache",
                                 "--max-workers=2", "-I", home / "dev.gradle", "btadevClient", option],
                                cwd=project, env=env, capture_output=True, text=True, timeout=120)
        assert result.returncode and reason in result.stderr, (result.stdout, result.stderr)

    append("src/main/java/example/Lamp.java", "// changed since the custom JAR was built")
    refuse("-Pdisabled", "disabled or skipped")
    refuse("-Pskip", "disabled or skipped")
    metadata = project / "src/main/resources/fabric.mod.json"
    metadata.write_text(json.dumps(dict(json.loads(metadata.read_text()), environment="server")))
    refuse("-PwrongSide", "targets server")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(dir=Path.home() / ".cache", prefix="btadev-gradle-") as temp:
        check(Path(temp))
