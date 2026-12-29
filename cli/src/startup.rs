//! Waits until a game is ready, and says why if it will not be.
//!
//! Minecraft explains a failed start only in its log. That file outlives the game, so what an earlier game wrote
//! there is told apart from what this one does, and only the rest is read.

use crate::link::{self, Cancel, Error};
use crate::logs::{self, Entry, shorten};
use crate::os;
use crate::request::{Level, Request};
use crate::run::Run;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use std::collections::VecDeque;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::mpsc::{RecvTimeoutError, channel};
use std::thread::{self, sleep};
use std::time::{Duration, Instant, SystemTime};

const POLL: Duration = Duration::from_millis(100);
/// For a process to end, and for Gradle to say so.
const LINGER: Duration = Duration::from_secs(15);
/// The game asks its own question after 3 seconds. If it never does, a log that stays silent this long decides.
const SILENCE: Duration = Duration::from_secs(10);
/// For the rest of an entry, or the crash report, to be written.
const SETTLE: Duration = Duration::from_secs(1);
const READ_LIMIT: u64 = 8 << 20;
const ENTRY_LIMIT: usize = 64 << 10;
const SIDES: [&str; 2] = ["client", "server"];
const ELEMENTS: usize = 20;

/// Minecraft's own words, the same in every supported version, on a client and on a server.
const NOT_LOADED: &str = "can't proceed with server load";
const REGISTRIES: &str = "Registry loading errors";
/// What it says once the data of a world did load. A failure before that is history.
const LOADED: [&str; 2] = ["Starting integrated minecraft server", "Starting minecraft server version"];
/// Fabric Loader's words for a game that will not start. It may show them in a window and wait.
const LOADER: &[&str] = &["An exception has occurred while trying to start the game!", "Better than Adventure has crashed!", "Incompatible mod", "Could not execute entrypoint", "Minecraft has crashed!", "Failed to load mods", "Mod resolution failed"];

/// The logs as an earlier game left them.
#[derive(Clone, Default, Deserialize, Serialize)]
pub struct Before {
    logs: [Option<(u64, u64)>; 2],
    /// A game was running already, so the log may be its own.
    running: bool,
}

impl Before {
    fn from_launch(launch: &Value) -> Option<Self> {
        serde_json::from_value(launch.get("before")?.clone()).ok()
    }

    pub fn for_wait(run: &Run) -> Self {
        if let Some(launch) = super::last(run)
            && (super::launching(run) || (launch["state"] == "failed" && !os::locked(&run.dir.join("lock")) && !os::locked(&super::build_lock(run))))
            && let Some(before) = Self::from_launch(&launch)
        {
            return before;
        }
        Self::now(run)
    }

    pub fn now(run: &Run) -> Before {
        let running = os::locked(&run.dir.join("lock")) || (os::locked(&super::build_lock(run))
            && logs::modified(&run.dir.join("resources")).zip(logs::modified(&super::build_lock(run))).is_some_and(|(prepared, build)| prepared >= build));
        Before { logs: SIDES.map(|side| identify(&run.dir.join(side)).map(|(_, id, size)| (id, size))), running }
    }
}

fn identify(game: &Path) -> Option<(File, u64, u64)> {
    let file = File::open(game.join("logs/latest.log")).ok()?;
    let id = os::file_id(&file).ok()?;
    let size = file.metadata().ok()?.len();
    Some((file, id, size))
}

/// The log of the game that `before` came before, if it has one yet.
fn current(run: &Run, before: &Before) -> Option<(PathBuf, File, u64, u64)> {
    let game = logs::game(run)?;
    let (file, id, size) = identify(&game)?;
    let side = SIDES.iter().position(|side| game.ends_with(side))?;
    let ours = if before.running {
        // dev.gradle writes the resources just before a game starts.
        let prepared = logs::modified(&run.dir.join("resources"));
        prepared.is_none_or(|time| file.metadata().and_then(|m| m.modified()).is_ok_and(|written| written >= time))
    } else {
        before.logs[side] != Some((id, size))
    };
    ours.then_some((game, file, id, size))
}

/// Follows the log and keeps what matters for a start.
struct Watch<'a> {
    run: &'a Run,
    before: &'a Before,
    /// Its directory, the ID of its log and how far that was read.
    game: Option<(PathBuf, u64, u64)>,
    /// The beginning of a line.
    rest: Vec<u8>,
    last: Option<Entry>,
    registries: Option<Entry>,
    /// Why a world did not load, and the registry errors that came before it.
    world: Option<(Entry, Option<Entry>)>,
    loader: Option<Entry>,
    errors: VecDeque<Entry>,
    /// When something was last written.
    written: Instant,
}

impl<'a> Watch<'a> {
    fn new(run: &'a Run, before: &'a Before) -> Watch<'a> {
        let mut watch = Watch { run, before, game: None, rest: vec![], last: None, registries: None, world: None, loader: None, errors: VecDeque::new(), written: Instant::now() };
        watch.look();
        watch
    }

    /// Reads what is new. False if this game has no log yet.
    fn look(&mut self) -> bool {
        let Some((game, mut file, id, size)) = current(self.run, self.before) else {
            // Another game is about to replace it.
            self.forget();
            return false;
        };
        let known = self.game.as_ref().is_some_and(|(path, known, read)| *path == game && *known == id && *read <= size);
        if !known {
            self.forget();
            self.game = Some((game, id, 0));
        }
        let read = &mut self.game.as_mut().expect("it was just set").2;
        if *read == size {
            return true;
        }
        self.written = Instant::now();
        if size - *read > READ_LIMIT {
            *read = size - READ_LIMIT;
            self.rest.clear();
        }
        let mut bytes = vec![];
        if file.seek(SeekFrom::Start(*read)).and_then(|_| file.take(size - *read).read_to_end(&mut bytes)).is_err() {
            return true;
        }
        *read += bytes.len() as u64;
        self.rest.append(&mut bytes);
        let whole = self.rest.iter().rposition(|b| *b == b'\n').map_or(0, |n| n + 1);
        let lines: Vec<u8> = self.rest.drain(..whole).collect();
        for line in String::from_utf8_lossy(&lines).lines() {
            self.line(line);
        }
        // A line without an end.
        if self.rest.len() > ENTRY_LIMIT {
            self.rest.clear();
        }
        true
    }

    fn forget(&mut self) {
        self.game = None;
        self.rest.clear();
        self.errors.clear();
        (self.last, self.registries, self.world, self.loader) = (None, None, None, None);
    }

    fn line(&mut self, line: &str) {
        let Some(entry) = logs::parse(line) else {
            if let Some(last) = self.last.as_mut().filter(|e| e.text.len() + line.len() < ENTRY_LIMIT) {
                last.text.push('\n');
                last.text.push_str(line);
            }
            return;
        };
        self.file();
        if LOADED.iter().any(|words| entry.text.contains(words)) {
            (self.world, self.registries) = (None, None);
        }
        self.last = Some(entry);
    }

    /// Puts the last entry where it belongs, now that it is complete.
    fn file(&mut self) {
        let Some(entry) = self.last.take() else { return };
        // Only the first line, since anything may be quoted below it.
        let says = |words: &str| first_line(&entry.text).contains(words);
        if says(NOT_LOADED) {
            self.world = Some((entry, self.registries.take()));
        } else if says(REGISTRIES) {
            self.registries = Some(entry);
        } else if entry.level == Level::Error {
            if LOADER.iter().any(|words| says(words)) {
                // BTA logs a second, generic banner on exit. Keep the original exception.
                if self.loader.is_none() || logs::cause(&entry.text).is_some() {
                    self.loader = Some(entry);
                }
            } else {
                self.errors.push_back(entry);
                if self.errors.len() > 3 {
                    self.errors.pop_front();
                }
            }
        }
    }

    /// Whether the world did not load, also if nothing was logged after that yet.
    fn world_failed(&self) -> bool {
        self.world.is_some() || self.last.as_ref().is_some_and(|e| first_line(&e.text).contains(NOT_LOADED))
    }

    fn loader_failed(&self) -> bool {
        self.loader.is_some() || self.last.as_ref().is_some_and(|e| e.level == Level::Error && LOADER.iter().any(|words| first_line(&e.text).contains(words)))
    }

    fn fatal(&self) -> bool {
        self.loader_failed() || self.game.as_ref().is_some_and(|(game, _, _)| {
            File::open(game.join("logs/latest.log")).ok().and_then(|file| logs::crash(game, &file)).is_some()
        })
    }

    /// What went wrong so far: in one line, and in detail. If the game ended, also what only may have to do with it.
    fn explain(&mut self, ended: bool) -> (Option<String>, Map<String, Value>) {
        let mut detail = Map::new();
        if !self.look() {
            return (None, detail);
        }
        // Nothing comes after the last entry of a game that is stuck or gone.
        self.file();
        let game = self.game.as_ref().expect("there is a log").0.clone();
        let log = game.join("logs/latest.log");
        detail.insert("game_log".into(), json!(log));
        let mut because = None;
        let mut errors = vec![];
        let registries = self.world.as_ref().map_or(self.registries.as_ref(), |(_, registries)| registries.as_ref());
        if let Some(entry) = registries {
            errors.push(entry);
            let found = elements(&entry.text);
            if let Some(first) = found.first() {
                let more = if found.len() > 1 { format!(" (and {} more)", found.len() - 1) } else { String::new() };
                because = Some(format!("{} in {}: {}{more}", first.element, first.registry, first.cause));
                let shown: Vec<Value> = found.iter().take(ELEMENTS).map(|e| json!({"registry": e.registry, "element": e.element, "cause": e.cause})).collect();
                detail.insert("registry_errors".into(), json!(shown));
            }
        }
        if let Some((entry, _)) = &self.world {
            errors.push(entry);
            because = because.or_else(|| cause(&entry.text));
        }
        if let Some(entry) = &self.loader {
            errors.push(entry);
            because = because.or_else(|| cause(&entry.text)).or_else(|| Some(first_line(&entry.text).to_string()));
        }
        if let Some(report) = File::open(&log).ok().and_then(|file| logs::crash(&game, &file)) {
            because = because.or_else(|| report["text"].as_str().and_then(logs::exception).map(String::from));
            detail.insert("crash_report".into(), report);
        }
        if ended && because.is_none() {
            errors.extend(&self.errors);
        }
        if !errors.is_empty() {
            let shown: Vec<Value> = errors.iter().map(|e| json!({"time": e.time, "level": e.level, "thread": e.thread, "text": shorten(&brief(&e.text))})).collect();
            detail.insert("errors".into(), json!(shown));
        }
        (because.map(|b| shorten(&b)), detail)
    }
}

fn first_line(text: &str) -> &str {
    text.lines().next().unwrap_or_default()
}

struct Element {
    registry: String,
    element: String,
    cause: String,
}

/// The entries that could not be read, which the log lists as `> registry`, `>> element` and an exception.
fn elements(text: &str) -> Vec<Element> {
    let named = |line: &str| line.rsplit_once(" in ").map_or(line, |(_, name)| name).trim_end_matches(':').trim_start_matches("registry ").trim_start_matches("element ").to_string();
    let mut registry = String::from("a registry");
    let mut found: Vec<Element> = vec![];
    for line in text.lines() {
        if let Some(rest) = line.strip_prefix(">> ") {
            found.push(Element { registry: registry.clone(), element: named(rest), cause: String::new() });
        } else if let Some(rest) = line.strip_prefix("> ") {
            registry = named(rest);
        } else if let Some(last) = found.last_mut() {
            let deeper = line.strip_prefix("Caused by: ");
            if deeper.is_some() || last.cause.is_empty() {
                last.cause = message(deeper.unwrap_or(line)).chars().take(600).collect();
            }
        }
    }
    found
}

/// Without the class of the exception, if there is anything else.
fn message(line: &str) -> &str {
    match line.split_once(": ") {
        Some((class, text)) if class.contains('.') && !class.contains(' ') && !text.is_empty() => text,
        _ => line,
    }
}

fn cause(text: &str) -> Option<String> {
    logs::cause(text).map(String::from)
}

/// What an entry says without the frames of its stack traces.
fn brief(text: &str) -> String {
    text.lines().filter(|line| !line.starts_with("\tat ") && !line.trim().is_empty() && !line.starts_with("\t... ")).collect::<Vec<_>>().join("\n")
}

/// What the log of this game says about its start, for a status.
pub fn diagnose(run: &Run, before: &Before, ended: bool) -> (Option<String>, Map<String, Value>) {
    Watch::new(run, before).explain(ended)
}

fn with(because: Option<String>, message: &str) -> String {
    because.map_or(message.into(), |because| format!("{message}: {because}"))
}

fn error(code: &str, message: String, detail: Map<String, Value>) -> Error {
    Error { code: code.into(), message, detail: (!detail.is_empty()).then_some(Value::Object(detail)) }
}

/// A managed launch has its own output and a snapshot of the old logs.
/// A manual Gradle run has neither. Never attach a previous worker's report to it.
fn launch_detail(run: &Run, launch: &Value, held: bool) -> Value {
    let mut detail = json!({"run": run.name, "log": super::log_file(run)});
    for (key, value) in launch.as_object().into_iter().flatten() {
        if !["pid", "begun", "ended", "detached", "before", "owner_pid"].contains(&key.as_str()) {
            detail[key] = value.clone();
        }
    }
    if launch["state"] == "building" {
        detail["state"] = json!(if held { "starting" } else { "building" });
        detail["owner"] = json!(if launch["detached"] == true {
            "external"
        } else if launch["owner_pid"].as_str().and_then(|pid| pid.parse().ok()) == Some(std::process::id()) {
            "this_server"
        } else {
            "another_server"
        });
    } else {
        super::failure_output(run, &mut detail);
    }
    detail
}

fn failed(watch: &mut Watch, launch: Option<&Value>) -> Error {
    let (because, detail) = watch.explain(true);
    let Some(launch) = launch else {
        return error("startup_failed", with(because, "the game ended before it was ready"), detail);
    };
    let mut out = launch_detail(watch.run, launch, false);
    out.as_object_mut().unwrap().extend(detail);
    let because = because.or_else(|| out["because"].as_str().or(out["reason"].as_str()).map(String::from));
    let state = launch["state"].as_str().unwrap_or("ended");
    if state == "building" {
        return Error { code: "startup_failed".into(), message: with(because, "the game failed during startup"), detail: Some(out) };
    }
    Error { code: "startup_failed".into(), message: with(because, &format!("the launch {state} before the game was ready")), detail: Some(out) }
}

pub fn wait_ready(run: &Run, request: &Request, cancel: &Cancel) -> Result<Value, Error> {
    let deadline = Instant::now() + link::timeout(request)?;
    let begun = super::milliseconds();
    let before = if super::launching(run) { Before::for_wait(run) } else { Before::now(run) };
    let mut watch = Watch::new(run, &before);
    let mut idle = Instant::now();
    let mut seen_game = false;
    let mut seen_build = false;
    let initial_build = logs::modified(&super::build_lock(run));
    let mut gone = None::<Instant>;
    let mut refused = None::<Instant>;
    loop {
        if cancel.is_cancelled() {
            return Err(Error::new("cancelled", "cancelled"));
        }
        let held = run.check()? && os::locked(&run.dir.join("lock"));
        let live = super::launching(run);
        let building = os::locked(&super::build_lock(run));
        let ours = watch.look();
        seen_build |= !live && (building || logs::modified(&super::build_lock(run)) > initial_build);
        let left = deadline.saturating_duration_since(Instant::now());
        if !live && !held && !building {
            if let Some(launch) = super::last(run).filter(|l| l["state"] != "building") {
                let just_ended = launch["ended"].as_u64().is_some_and(|ended| ended >= begun);
                // Give a wrapper launched alongside this wait time to claim build.lock
                // before surfacing a failure from a previous invocation.
                let old_failure = !ours && !seen_build && !seen_game && launch["state"] == "failed"
                    && idle.elapsed() >= os::GRADLE_STARTS + SETTLE && !super::building(run, None);
                if just_ended || old_failure {
                    let before = Before::from_launch(&launch).unwrap_or_else(|| before.clone());
                    return Err(failed(&mut Watch::new(run, &before), Some(&launch)));
                }
            }
            if seen_game || seen_build {
                if gone.get_or_insert_with(Instant::now).elapsed() >= SETTLE || left.is_zero() {
                    return Err(failed(&mut watch, None));
                }
            } else if (left.is_zero() || (request.timeout_ms().is_none() && idle.elapsed() >= super::IDLE)) && !ours {
                if !super::building(run, None) {
                    return Err(earlier(run));
                }
                idle = Instant::now();
            }
        } else {
            gone = None;
            idle = Instant::now();
        }
        seen_game |= held && ours;
        let outcome = if left.is_zero() {
            let (because, detail) = watch.explain(false);
            Err(error("timeout", with(because, "the game is not ready yet and still starting. Wait again"), detail))
        } else if held && os::connect(&run.socket()).is_ok() {
            match ask(run, &mut watch, request, deadline, cancel) {
                Err(e) if matches!(e.code.as_str(), "connection_lost" | "not_running" | "stopping") => {
                    // A managed worker records the exit code shortly after its game exits.
                    let until = deadline.min(Instant::now() + LINGER);
                    while (if live { super::launching(run) } else { os::locked(&run.dir.join("lock")) }) && Instant::now() < until {
                        if cancel.is_cancelled() {
                            return Err(Error::new("cancelled", "cancelled"));
                        }
                        if watch.look() && watch.fatal() && (!live || watch.written.elapsed() >= SETTLE) {
                            break;
                        }
                        sleep(POLL);
                    }
                    if live && !super::launching(run) {
                        return Err(failed(&mut watch, super::last(run).as_ref()));
                    }
                    if !os::locked(&run.dir.join("lock")) || watch.fatal() {
                        return Err(failed(&mut watch, None));
                    }
                    return Err(e);
                }
                result => result,
            }
        } else {
            // Loader and crash dialogs can leave a process alive without a bridge.
            if watch.fatal() {
                if refused.get_or_insert_with(Instant::now).elapsed() >= SETTLE {
                    return Err(failed(&mut watch, super::last(run).filter(|_| live).as_ref()));
                }
            } else {
                refused = None;
            }
            sleep(POLL.min(left));
            continue;
        };
        return outcome.map_err(|mut e| {
            if matches!(e.code.as_str(), "timeout" | "world_failed" | "startup_failed") {
                let mut out = super::last(run).filter(|_| live).map_or_else(
                    || json!({"run": run.name, "state": if held { "starting" } else { "building" }}),
                    |l| launch_detail(run, &l, held),
                );
                if let Some(Value::Object(detail)) = e.detail.take() {
                    out.as_object_mut().unwrap().extend(detail);
                }
                e.detail = Some(out);
            }
            e
        });
    }
}

/// No game came. The last one may have failed before anyone waited for it, which is not said to be about this start.
fn earlier(run: &Run) -> Error {
    let mut error = run.not_running();
    let (because, mut detail) = diagnose(run, &Before { running: true, ..Before::default() }, false);
    let Some(because) = because else { return error };
    let ago = detail["game_log"].as_str().and_then(|log| logs::modified(Path::new(log))).and_then(|time| SystemTime::now().duration_since(time).ok());
    if let Some(ago) = ago {
        detail.insert("ended_s_ago".into(), json!(ago.as_secs()));
        error.message += &format!(". The last game ended {} s ago: {because}", ago.as_secs());
    }
    error.detail = Some(json!({"last_game": detail}));
    error
}

/// Asks a game that answers, and watches its log meanwhile.
fn ask(run: &Run, watch: &mut Watch, request: &Request, deadline: Instant, cancel: &Cancel) -> Result<Value, Error> {
    let mut request = request.clone();
    let left = deadline.saturating_duration_since(Instant::now());
    request.set_timeout(Some((left.as_millis() as u64).max(1)));
    // A failure from before may be one that someone is just getting over.
    let known = watch.world_failed();
    let inner = Cancel::default();
    let (send, answer) = channel();
    let mut silent = false;
    let mut refused = None::<Instant>;
    let mut fatal = false;
    let result = thread::scope(|scope| {
        scope.spawn(|| {
            let _ = send.send(link::send(run, &request, &inner));
        });
        loop {
            match answer.recv_timeout(POLL) {
                Ok(result) => break result.map(|r| r.0),
                Err(RecvTimeoutError::Disconnected) => break Err(Error::new("connection_lost", "the request ended without an answer")),
                Err(RecvTimeoutError::Timeout) => {}
            }
            watch.look();
            silent |= !known && watch.world_failed() && watch.written.elapsed() >= SILENCE;
            if watch.fatal() {
                fatal |= refused.get_or_insert_with(Instant::now).elapsed() >= SETTLE;
            } else {
                refused = None;
            }
            if silent || fatal || cancel.is_cancelled() || Instant::now() >= deadline + Duration::from_millis(250) {
                inner.cancel();
            }
        }
    });
    let mut failure = match result {
        Err(e) => e,
        ready => return ready,
    };
    if cancel.is_cancelled() {
        return Err(Error::new("cancelled", "cancelled"));
    }
    if fatal {
        return Err(failed(watch, None));
    }
    if failure.code == "cancelled" && !silent {
        failure = Error::new("timeout", "the game did not respond before the deadline");
    }
    if !silent && !["screen_waiting", "world_failed", "timeout"].contains(&failure.code.as_str()) {
        return Err(failure);
    }
    let (because, mut detail) = watch.explain(false);
    if watch.world.is_none() {
        if failure.code == "timeout" && !detail.is_empty() {
            failure.message = with(because, &failure.message);
            failure.detail = Some(Value::Object(detail));
        }
        return Err(failure);
    }
    // Back at the title there is nothing to choose. Other screens offer a way out, such as safe mode.
    let title = failure.detail.as_ref().and_then(|d| d["class"].as_str()).is_some_and(|class| class.ends_with("TitleScreen"));
    if silent || title || failure.code == "world_failed" {
        if let Some(screen) = failure.detail {
            detail.insert("screen".into(), screen.get("screen").cloned().unwrap_or(screen));
        }
        let message = with(because, "the test world did not load") + ". The game still runs. Stop it, fix that and start it again";
        return Err(error("world_failed", message, detail));
    }
    failure.message = with(because, &(failure.message + ". The test world did not load"));
    let mut screen = failure.detail.take().and_then(|d| d.as_object().cloned()).unwrap_or_default();
    screen.append(&mut detail);
    failure.detail = Some(Value::Object(screen));
    Err(failure)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn broken_registry_entries_have_their_own_cause() {
        // As 26 writes it, and as 1.20.1 does.
        let new = elements("Registry loading errors:\n> Errors in registry minecraft:worldgen/biome:\n>> Errors in element a:b:\njava.lang.IllegalStateException: Failed to parse a:b from pack a\n\tat x.Y\nCaused by: java.lang.IllegalStateException: No key effects\n\t... 3 more\n>> Errors in element a:c:\njava.lang.Error\n\tat x.Y");
        let shown: Vec<_> = new.iter().map(|e| (e.registry.as_str(), e.element.as_str(), e.cause.as_str())).collect();
        assert_eq!(shown, [("minecraft:worldgen/biome", "a:b", "No key effects"), ("minecraft:worldgen/biome", "a:c", "java.lang.Error")]);
        assert!(elements("Registry loading errors:\n").is_empty());
    }

    #[test]
    fn a_stack_trace_has_a_cause() {
        assert_eq!(cause("broke\na.Outer: x\n\tat a.B\nCaused by: a.Middle: y\n\tat a.B\nCaused by: a.Root: z\n\t... 3 more").as_deref(), Some("a.Root: z"));
        assert_eq!(cause("broke\na.Error: x\n\tat a.B").as_deref(), Some("a.Error: x"));
        assert_eq!(cause("only words"), None);
        assert_eq!(brief("broke\na.Error: x\n\tat a.B\n\t... 3 more\n\nCaused by: b"), "broke\na.Error: x\nCaused by: b");
        assert_eq!(message("java.lang.Error: x: y"), "x: y");
        assert_eq!(message("not a class: y"), "not a class: y");
    }
}
