#!/usr/bin/env python3
"""Checks what `wait ready` says about a game that does not get ready, from a shell and over MCP, with stand-ins
for Gradle and Minecraft that log what the real ones do.

Needs only a built btadev (BTADEV, by default dist/bin/btadev). Every check has its own project and runs at the
same time as the others. Takes under half a minute. Names select checks.
"""
import hashlib, json, os, shutil, socket, struct, subprocess, sys, tempfile, threading, time, traceback
from concurrent.futures import ThreadPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "lifecycle"))

INFO = "[12:00:01] [Render thread/INFO] (Minecraft) "
OTHER = "[12:00:02] [Worker-Main-1/ERROR] (Minecraft) Couldn't parse data file 'example:gem' from 'example:recipe/gem.json'\njava.lang.IllegalStateException: Not a recipe\n\tat a.B.c(B.java:1)\n"
REALMS = "[12:00:02] [Download-1/ERROR] (Minecraft) Couldn't connect to realms\ncom.example.RealmsError: no\n\tat a.B.c(B.java:1)\n"
REGISTRIES = """[12:00:03] [Worker-Main-8/ERROR] (Minecraft) Registry loading errors:
> Errors in registry minecraft:worldgen/biome:
>> Errors in element example:swamp:
java.lang.IllegalStateException: Failed to parse example:swamp from pack example
\tat knot//net.minecraft.resources.Registry.load(Registry.java:112)
Caused by: java.lang.IllegalStateException: No key features in MapLike[{"temperature":1}]
\tat knot//com.mojang.serialization.DataResult.getOrThrow(DataResult.java:81)
\t... 19 more
>> Errors in element example:bog:
java.lang.IllegalStateException: Failed to parse example:bog from pack example
\tat knot//net.minecraft.resources.Registry.load(Registry.java:112)

"""
NOT_LOADED = """[12:00:04] [Render thread/WARN] (Minecraft) Failed to load datapacks, can't proceed with server load
java.util.concurrent.ExecutionException: java.lang.IllegalStateException: Failed to load registries due to errors
\tat java.base/java.util.concurrent.CompletableFuture.get(CompletableFuture.java:2094)
Caused by: java.lang.IllegalStateException: Failed to load registries due to errors
\t... 13 more
"""
COMMANDS = NOT_LOADED.replace("Failed to load registries due to errors", "the mod's commands threw")
LOADED = "[12:00:09] [Server thread/INFO] (Minecraft) Starting integrated minecraft server version 26.4.1\n"
LOADER = "[12:00:01] [main/ERROR] (FabricLoader) Incompatible mods found!\nnet.fabricmc.loader.impl.FormattedException: Some of your mods are incompatible: example needs fabric-api\n\tat a.B.c(B.java:1)\n"
CRASH = "---- Minecraft Crash Report ----\n// Oops\n\nTime: now\nDescription: Initializing game\n\njava.lang.RuntimeException: example broke\n\tat a.B.c(B.java:1)\n\n\nA detailed walkthrough of the error\n"
TITLE = ["asks", "net.minecraft.client.gui.screens.TitleScreen", "Title Screen"]
REPAIR = ["asks", "net.minecraft.client.gui.screens.DatapackLoadFailureScreen", "Errors in currently selected data packs"]


def play(run, steps):
    """Stands in for Minecraft with the bridge. Does one step after the other."""
    from fake_socket import listen
    held, state = [], {"answer": None}
    game = os.path.join(run, "client")
    logs = os.path.join(game, "logs")
    os.makedirs(logs, mode=0o700, exist_ok=True)
    latest = os.path.join(logs, "latest.log")
    # The next game starts a new file and keeps the old one under another name.
    if os.path.exists(latest):
        os.replace(latest, os.path.join(logs, f"{time.time_ns()}.log"))
    log = open(latest, "w", encoding="utf-8", newline="")

    def serve(server):
        while True:
            connection, _ = server.accept()
            threading.Thread(target=answer, args=(connection,), daemon=True).start()

    def answer(connection):
        whole = getattr(socket, "MSG_WAITALL", 0)
        with connection:
            head = connection.recv(4, whole)
            if len(head) < 4:
                return
            request = json.loads(connection.recv(struct.unpack(">I", head)[0], whole))
            if request["tool"] == "mc_state":
                message = {"result": {"kind": "client", "client": {"ready": state["answer"] == {"result": {"ready": True}}}}}
            elif request["tool"] == "mc_world":
                message = {"result": {"saved": True}}
            else:
                end = time.monotonic() + request["timeout_ms"] / 1000
                while not (message := state["answer"]) and time.monotonic() < end:
                    time.sleep(0.05)
                message = message or {"error": {"code": "timeout", "message": "the server is still starting"}}
            body = json.dumps(message).encode()
            connection.sendall(struct.pack(">I", len(body)) + b"J" + body)
            if request["tool"] == "mc_world":
                os._exit(0)

    for step, *args in steps:
        if step == "log":
            log.write(args[0])
            log.flush()
        elif step == "noise":
            for n in range(args[0]):
                log.write(INFO + f"line {n} " + "x" * 1000 + "\n")
            log.flush()
        elif step == "lock":
            lock = open(os.path.join(run, "lock"), "w")
            if sys.platform == "win32":
                import msvcrt
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.lockf(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            held.append(lock)
        elif step == "listen":
            path = os.path.join(run, "sock")
            if os.path.exists(path):
                os.unlink(path)
            threading.Thread(target=serve, args=(listen(path),), daemon=True).start()
        elif step == "asks":
            screen = {"class": args[0], "title": args[1]}
            state["answer"] = {"error": {"code": "screen_waiting", "message": "the world is not open and it waits for a choice. Read tree and click one", "detail": screen}}
        elif step == "thinks":
            state["answer"] = None
        elif step == "ready":
            state["answer"] = {"result": {"ready": True}}
        elif step == "crash":
            os.makedirs(os.path.join(game, "crash-reports"), exist_ok=True)
            with open(os.path.join(game, "crash-reports", f"crash-{time.time_ns()}-client.txt"), "w") as file:
                file.write(args[0])
        elif step == "sleep":
            time.sleep(args[0])
        elif step == "until":
            while not os.path.exists(os.path.join(run, args[0])):
                time.sleep(0.05)
        elif step == "exit":
            os._exit(args[0])
    time.sleep(120)


def gradle(root):
    """Stands in for the project's Gradle wrapper."""
    import signal
    with open(os.path.join(root, "steps"), encoding="utf-8") as file:
        steps = json.load(file)
    with open(os.path.join(root, "task"), "w") as task:
        task.write(sys.argv[-1])
    print("> Task :compileJava", flush=True)
    if steps == "broken build":
        print("error: ';' expected\n\nFAILURE: Build failed with an exception.\n\n* What went wrong:\nExecution failed for task ':compileJava'.\n> Compilation failed; see the compiler output below.\n\n* Try:\n> Run with --scan\n\nBUILD FAILED", file=sys.stderr)
        sys.exit(1)
    run = directory(os.environ["BTADEV_DIR"], root)
    os.makedirs(run, mode=0o700, exist_ok=True)
    with open(os.path.join(run, "resources"), "w"):
        pass
    game = subprocess.Popen([sys.executable, os.path.abspath(__file__), "--game", run, json.dumps(steps)])

    def end(*_):
        game.terminate()
        sys.exit(143)

    signal.signal(signal.SIGINT if sys.platform == "win32" else signal.SIGTERM, end)
    while game.poll() is None:
        time.sleep(0.05)
    if game.returncode:
        print(f"* What went wrong:\nExecution failed for task ':runClient'.\n> Process 'command 'java'' finished with non-zero exit value {game.returncode}\n\n* Try:\n> Run with --scan\n\nBUILD FAILED", file=sys.stderr)
        sys.exit(1)


def directory(base, root):
    return os.path.join(base, "runs", f"one-{hashlib.sha256(f'{root}{chr(0)}one'.encode()).hexdigest()[:12]}")


if sys.argv[1:2] == ["--game"]:
    play(sys.argv[2], json.loads(sys.argv[3]))
if sys.argv[1:2] == ["--gradle"]:
    gradle(sys.argv[2])
    sys.exit()

from mcp import BTADEV, Refused, Server
from processes import WINDOWS, find, kill

CHECKS = []


def check(body):
    CHECKS.append(body)
    return body


class Project:
    def __init__(self, base):
        self.root = os.path.join(base, "project")
        os.mkdir(self.root)
        with open(os.path.join(self.root, "gradlew"), "w") as file:
            file.write(f'#!/bin/sh\nexec "{sys.executable}" "{os.path.abspath(__file__)}" --gradle "{self.root}" "$@"\n')
        os.chmod(os.path.join(self.root, "gradlew"), 0o755)
        if WINDOWS:
            with open(os.path.join(self.root, "gradlew.bat"), "w") as file:
                file.write(f'@"{sys.executable}" "{os.path.abspath(__file__)}" --gradle "{self.root}" %*\n@exit /b %errorlevel%\n')
        open(os.path.join(self.root, "settings.gradle"), "w").close()
        open(os.path.join(base, "dev.gradle"), "w").close()
        self.env = {"BTADEV_HOME": base, "BTADEV_DIR": os.path.join(base, "d"), "BTADEV_RUN": "one", "BTADEV_PROJECT": self.root}
        self.run = directory(self.env["BTADEV_DIR"], self.root)
        os.makedirs(os.path.dirname(self.run), mode=0o700)
        self.servers, self.shells = [], []

    def steps(self, *steps):
        with open(os.path.join(self.root, "steps"), "w", encoding="utf-8") as file:
            json.dump(steps[0] if isinstance(steps[0], str) else steps, file)

    def server(self):
        self.servers.append(Server(self.root, **self.env))
        return self.servers[-1]

    def shell(self):
        """Starts the game as a user does, without mc_run."""
        self.shells.append(subprocess.Popen([os.path.join(self.root, "gradlew.bat" if WINDOWS else "gradlew")], cwd=self.root, env={**os.environ, **self.env}, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
        return self.shells[-1]

    def begin(self):
        """A CLI that waits already when the game is started."""
        waiting = subprocess.Popen([BTADEV, "--timeout", "60s", "wait", "ready"], cwd=self.root, env={**os.environ, **self.env}, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        time.sleep(1)
        return waiting

    def cli(self, timeout="60s"):
        return outcome(subprocess.Popen([BTADEV, "--timeout", timeout, "wait", "ready"], cwd=self.root, env={**os.environ, **self.env}, stdout=subprocess.PIPE, stderr=subprocess.PIPE))

    def signal(self, name):
        open(os.path.join(self.run, name), "w").close()

    def processes(self):
        return find("BTADEV_DIR", self.env["BTADEV_DIR"])


def outcome(process):
    out, err = process.communicate(timeout=90)
    if process.returncode:
        return json.loads(err)["error"]
    return json.loads(out)


def quick(begun, limit=25):
    """Far below every deadline here, but no measurement: many checks run at once."""
    assert time.monotonic() - begun < limit, f"it took {time.monotonic() - begun:.0f} s"


STARTS = [["log", INFO + "Loading\n"], ["lock"], ["listen"]]


@check
def broken_registries_are_named(project):
    project.steps(*STARTS, ["log", REALMS + REGISTRIES + NOT_LOADED], TITLE)
    server, begun = project.server(), time.monotonic()
    server.call("mc_run", action="start")
    error = server.refused("world_failed", "mc_wait", **{"for": "ready"})
    quick(begun)
    assert "example:swamp in minecraft:worldgen/biome: No key features" in str(error) and "(and 1 more)" in str(error), error
    detail = error.detail
    assert [(e["registry"], e["element"]) for e in detail["registry_errors"]] == [("minecraft:worldgen/biome", "example:swamp"), ("minecraft:worldgen/biome", "example:bog")], detail
    assert detail["registry_errors"][1]["cause"] == "Failed to parse example:bog from pack example", detail
    assert detail["game_log"] == os.path.join(project.run, "client", "logs/latest.log") and detail["screen"]["title"] == "Title Screen", detail
    assert (detail["owner"], detail["state"]) == ("this_server", "starting") and "\tat " not in json.dumps(detail["errors"]), detail
    assert "realms" not in json.dumps(detail), detail
    status = server.call("mc_run", action="status")
    assert "example:swamp" in status["because"] and status["state"] == "starting", status
    # The same for a shell, which waits only now.
    assert project.cli()["code"] == "world_failed"
    assert server.call("mc_run", action="stop")["state"] == "stopped"


@check
def another_reason_is_named_too(project):
    project.steps(*STARTS, ["log", REALMS + COMMANDS], TITLE)
    project.shell()
    error = project.cli()
    assert error["code"] == "world_failed" and "the mod's commands threw" in error["message"] and "registry_errors" not in error["detail"], error


@check
def a_screen_with_a_way_out_still_asks(project):
    project.steps(*STARTS, ["log", REGISTRIES + NOT_LOADED], REPAIR, ["until", "safe"], ["thinks"], ["sleep", 12], ["log", LOADED], ["ready"])
    project.shell()
    error = project.cli()
    assert error["code"] == "screen_waiting" and error["detail"]["class"] == REPAIR[1] and "Read tree and click one" in error["message"], error
    assert "example:swamp" in error["message"] and error["detail"]["registry_errors"], error
    # Someone chose safe mode. That takes longer than a silent log is given, but the failure is an old one.
    project.signal("safe")
    time.sleep(0.5)
    assert project.cli() == {"ready": True}


@check
def an_ordinary_question_is_not_a_failure(project):
    project.steps(*STARTS, ["log", OTHER + REALMS], ["asks", "net.minecraft.client.gui.screens.ConfirmScreen", "Really?"])
    project.shell()
    error = project.cli()
    assert error["code"] == "screen_waiting" and error["detail"] == {"class": "net.minecraft.client.gui.screens.ConfirmScreen", "title": "Really?"}, error


@check
def harmless_errors_and_retries_are_not_failures(project):
    project.steps(*STARTS, ["log", OTHER + REGISTRIES + NOT_LOADED], ["sleep", 1], ["log", LOADED + OTHER], ["sleep", 1], ["ready"])
    server = project.server()
    server.call("mc_run", action="start")
    assert server.call("mc_wait", **{"for": "ready"}) == {"ready": True}
    status = server.call("mc_run", action="status")
    assert status["state"] == "ready" and "because" not in status and "errors" not in status, status


@check
def a_game_that_never_answers_is_given_up(project):
    project.steps(*STARTS, ["sleep", 1], ["log", REGISTRIES + NOT_LOADED])
    waiting, begun = project.begin(), time.monotonic()
    project.shell()
    error = outcome(waiting)
    quick(begun, 40)
    assert error["code"] == "world_failed" and "example:swamp" in error["message"], error


@check
def an_early_exit_has_its_code_and_reason(project):
    project.steps(["log", INFO + "Loading\n"], ["lock"], ["sleep", 1.5], ["crash", CRASH], ["exit", 7])
    server, begun = project.server(), time.monotonic()
    server.call("mc_run", action="start")
    error = server.refused("startup_failed", "mc_wait", **{"for": "ready"})
    quick(begun)
    detail = error.detail
    assert "java.lang.RuntimeException: example broke" in str(error) and detail["crash_report"]["file"].endswith("-client.txt"), error
    assert (detail["exit_code"], detail["game_exit_code"], detail["state"]) == (1, 7, "failed") and 1 <= detail["lifetime_s"] < 25, detail
    assert detail["log"].endswith("launch.log") and detail["game_log"].endswith("latest.log"), detail


@check
def a_shell_hears_of_an_early_exit(project):
    project.steps(["log", INFO + "Loading\n"], ["lock"], ["log", REALMS], ["sleep", 1.5], ["exit", 7])
    waiting, begun = project.begin(), time.monotonic()
    project.shell()
    error = outcome(waiting)
    quick(begun)
    # Nothing says why, so what it logged last may help.
    assert error["code"] == "startup_failed" and "Couldn't connect to realms" in json.dumps(error["detail"]["errors"]), error


@check
def a_server_that_ends_while_asked_says_why(project):
    project.steps(*STARTS, ["sleep", 1.5], ["log", REGISTRIES + NOT_LOADED], ["exit", 0])
    waiting = project.begin()
    project.shell()
    error = outcome(waiting)
    assert error["code"] == "startup_failed" and "example:swamp" in error["message"], error


@check
def a_loader_that_shows_its_error_is_not_waited_for(project):
    # No lock and no socket yet, and the process stays.
    project.steps(["log", LOADER])
    waiting, begun = project.begin(), time.monotonic()
    project.shell()
    error = outcome(waiting)
    quick(begun)
    assert error["code"] == "startup_failed" and "example needs fabric-api" in error["message"], error


@check
def an_older_log_is_not_about_this_start(project):
    project.steps(*STARTS, ["log", REGISTRIES + NOT_LOADED], ["crash", CRASH], ["exit", 7])
    assert project.shell().wait(30)
    time.sleep(0.2)
    nothing = project.cli("1s")
    assert nothing["code"] == "not_running" and "The last game ended" in nothing["message"] and nothing["detail"]["last_game"]["registry_errors"], nothing
    project.steps("broken build")
    server = project.server()
    server.call("mc_run", action="start")
    error = server.refused("startup_failed", "mc_wait", **{"for": "ready"})
    assert "Compilation failed" in str(error) and not {"errors", "registry_errors", "crash_report", "game_log", "game_exit_code"} & set(error.detail), error
    # A game that is only just replacing the log.
    project.steps(["sleep", 1], *STARTS, ["sleep", 1], ["ready"])
    waiting = project.begin()
    project.shell()
    assert outcome(waiting) == {"ready": True}


@check
def a_timeout_is_still_one(project):
    project.steps(*STARTS, ["log", OTHER])
    project.shell()
    time.sleep(1.5)
    error = project.cli("2s")
    assert error["code"] == "timeout" and error["message"] == "the server is still starting", error


@check
def a_wait_can_be_cancelled(project):
    project.steps(*STARTS)
    server = project.server()
    server.call("mc_run", action="start")
    for _ in range(2):  # While the game starts, and while it is asked.
        with ThreadPoolExecutor() as pool:
            waiting = pool.submit(server.refused, "cancelled", "mc_wait", **{"for": "ready"})
            time.sleep(0.5)
            begun = time.monotonic()
            server._send({"jsonrpc": "2.0", "method": "notifications/cancelled", "params": {"requestId": server.next}})
            waiting.result()
            quick(begun, 10)
        while not os.path.exists(os.path.join(project.run, "sock")):
            time.sleep(0.05)
    assert server.call("mc_run", action="stop")["state"] == "stopped"


@check
def a_normal_end_has_no_complaints(project):
    project.steps(*STARTS, ["log", REALMS + LOADED + OTHER], ["ready"], ["until", "leave"], ["exit", 0])
    server = project.server()
    server.call("mc_run", action="start")
    server.call("mc_wait", **{"for": "ready"})
    project.signal("leave")
    while (status := server.call("mc_run", action="status"))["state"] != "exited":
        time.sleep(0.1)
    assert status["exit_code"] == 0 and not {"errors", "because", "game_exit_code"} & set(status), status


@check
def a_huge_log_is_read_in_part(project):
    project.steps(*STARTS, ["noise", 30_000], ["log", REGISTRIES + NOT_LOADED], TITLE)
    project.shell()
    while not os.path.exists(os.path.join(project.run, "sock")):
        time.sleep(0.05)
    begun = time.monotonic()
    error = project.cli()
    quick(begun)
    assert error["code"] == "world_failed" and "example:swamp" in error["message"] and len(json.dumps(error)) < 20_000, error


@check
def a_crash_dialog_during_a_request_is_reported(project):
    project.steps(*STARTS, ["sleep", 0.5], ["crash", CRASH])
    waiting, begun = project.begin(), time.monotonic()
    project.shell()
    error = outcome(waiting)
    quick(begun, 10)
    assert error["code"] == "startup_failed" and error["detail"]["crash_report"]["text"].startswith("----"), error


@check
def a_manual_build_that_exits_before_the_game_is_reported(project):
    from processes import hold
    os.makedirs(project.run, mode=0o700)
    waiting = project.begin()
    with open(os.path.join(project.run, "build.lock"), "w") as lock:
        hold(lock)
        time.sleep(0.5)
    begun = time.monotonic()
    assert outcome(waiting)["code"] == "startup_failed"
    quick(begun, 10)


@check
def a_bta_crash_message_ends_a_wait(project):
    project.steps(["log", "[03:35:44] [Minecraft/ERROR]: Better than Adventure has crashed!\njava.lang.Error: bad mod\n\tat a.B\n"])
    waiting, begun = project.begin(), time.monotonic()
    project.shell()
    error = outcome(waiting)
    quick(begun, 10)
    assert error["code"] == "startup_failed" and "bad mod" in error["message"], error


@check
def dedicated_server_selects_its_gradle_task(project):
    project.steps(*STARTS, ["ready"])
    server = project.server()
    server.refused("bad_request", "mc_run", action="start", server=True, size="854x480")
    server.call("mc_run", action="start", server=True)
    assert server.call("mc_wait", **{"for": "ready"}) == {"ready": True}
    with open(os.path.join(project.root, "task")) as task:
        assert task.read() == "btadevServer"
    server.refused("bad_request", "mc_run", action="stop", timeout_ms=3600001)
    server.call("mc_run", action="stop")


@check
def a_bta_popup_is_a_crash_even_without_a_report(project):
    project.steps(*STARTS, ["ready"], ["until", "fail"], ["log", "[03:35:44] [Minecraft/ERROR]: Minecraft has crashed!\njava.lang.Error: broken tick\n\tat a.B\n"], ["exit", 1])
    game = project.shell()
    assert project.cli() == {"ready": True}
    project.signal("fail")
    assert game.wait(timeout=10)
    error = outcome(subprocess.Popen([BTADEV, "state"], cwd=project.root, env={**os.environ, **project.env}, stdout=subprocess.PIPE, stderr=subprocess.PIPE))
    assert error["code"] == "crashed" and "broken tick" in error["message"], error
    assert "crash_report" not in error["detail"] and error["detail"]["game_log"].endswith("latest.log"), error


def perform(body):
    base = tempfile.mkdtemp(prefix="btadev-st-", dir=os.path.expanduser("~/.cache"))
    project = None
    try:
        project = Project(base)
        body(project)
        return None
    except Exception:
        return traceback.format_exc()
    finally:
        if project:
            for pid in project.processes():
                kill(pid)
            for process in [s.process for s in project.servers] + project.shells:
                process.kill()
                process.wait()
        shutil.rmtree(base, ignore_errors=True)


wanted = [c for c in CHECKS if len(sys.argv) < 2 or any(n in c.__name__ for n in sys.argv[1:])]
with ThreadPoolExecutor(len(wanted)) as pool:
    results = list(pool.map(perform, wanted))
for body, error in zip(wanted, results):
    print("ok    " if error is None else "FAILED", body.__name__)
    if error:
        print(error)
sys.exit(any(results))
