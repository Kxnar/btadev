//! Finds and removes what using btadev left in a project.

use crate::link::Error;
use crate::os;
use crate::run::Run;
use serde_json::{Value, json};
use std::fs;
use std::io;
use std::ops::Range;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

/// Output of tools, not the project's own files.
const SKIPPED: [&str; 7] = [".git", ".gradle", ".idea", "build", "node_modules", "run", "target"];
const LARGEST: u64 = 2 << 20;
const RUN_LOCKS: [&str; 3] = ["lock", "launch.lock", "build.lock"];

struct Edit {
    file: PathBuf,
    text: String,
    entrypoints: Vec<String>,
}

#[derive(Default)]
struct Plan {
    edits: Vec<Edit>,
    remove: Vec<PathBuf>,
    kept: Vec<Value>,
    mentions: Vec<PathBuf>,
}

fn failed(path: &Path) -> impl FnOnce(io::Error) -> Error + '_ {
    move |e| Error::new("clean_failed", format!("{}: {e}", path.display()))
}

/// Every ordinary file, without following links.
fn walk(dir: &Path, cache: &Path, files: &mut Vec<PathBuf>) -> Result<(), Error> {
    for entry in fs::read_dir(dir).map_err(failed(dir))? {
        let entry = entry.map_err(failed(dir))?;
        let path = entry.path();
        if path == cache || (dir == cache && ["removed", "runs", "cleanup.lock"].iter().any(|n| entry.file_name() == *n)) {
            continue;
        }
        let kind = entry.file_type().map_err(failed(dir))?;
        if kind.is_dir() && !SKIPPED.iter().any(|s| entry.file_name() == *s) {
            let mut nested = false;
            // cleanup.lock also identifies an older cache when BTADEV_DIR
            // has changed since the last backup.
            for marker in [".git", "settings.gradle", "settings.gradle.kts", "gradlew", "gradlew.bat", "cleanup.lock"] {
                if path.join(marker).try_exists().map_err(failed(&path))? {
                    nested = true;
                    break;
                }
            }
            if !nested {
                walk(&path, cache, files)?;
            }
        } else if kind.is_file() {
            files.push(entry.path());
        }
    }
    Ok(())
}

fn string_end(text: &[u8], mut at: usize) -> usize {
    at += 1;
    while text[at] != b'"' {
        at += if text[at] == b'\\' { 2 } else { 1 };
    }
    at + 1
}

/// The members of the object that opens at `open`: key, and where key and value are. The text must be valid JSON.
fn members(text: &str, open: usize) -> Vec<(String, Range<usize>, usize)> {
    let bytes = text.as_bytes();
    let mut out = vec![];
    let mut at = open + 1;
    loop {
        while bytes[at].is_ascii_whitespace() || bytes[at] == b',' {
            at += 1;
        }
        if bytes[at] == b'}' {
            return out;
        }
        let start = at;
        at = string_end(bytes, at);
        let key = serde_json::from_str(&text[start..at]).unwrap_or_default();
        while bytes[at].is_ascii_whitespace() || bytes[at] == b':' {
            at += 1;
        }
        let value = at;
        let mut depth = 0;
        loop {
            match bytes[at] {
                b'"' => {
                    at = string_end(bytes, at);
                    continue;
                }
                b'{' | b'[' => depth += 1,
                b'}' | b']' | b',' if depth == 0 => break,
                b'}' | b']' => depth -= 1,
                _ => {}
            }
            at += 1;
        }
        let end = value + text[value..at].trim_end().len();
        out.push((key, start..end, value));
    }
}

/// Takes the btadev entrypoints out of a fabric.mod.json and leaves the rest as it was written.
/// Gives the new text, the entrypoints' names and the classes they listed.
fn without_entrypoints(text: &str) -> Option<(String, Vec<String>, Vec<String>)> {
    let mut json: Value = serde_json::from_str(text).ok()?;
    let points = json.get_mut("entrypoints")?.as_object_mut()?;
    let names: Vec<String> = points.keys().filter(|k| k.starts_with("btadev:")).cloned().collect();
    if names.is_empty() {
        return None;
    }
    let mut classes = vec![];
    for name in &names {
        for class in points.remove(name)?.as_array().into_iter().flatten() {
            classes.extend(class.as_str().or_else(|| class["value"].as_str()).map(String::from));
        }
    }
    let mut entries = members(text, text.find('{')?).into_iter().filter(|m| m.0 == "entrypoints");
    let (_, _, open) = entries.next()?;
    if entries.next().is_some() {
        return None;
    }
    let all = members(text, open);
    let ours = |i: usize| names.contains(&all[i].0);
    let last = all.len() - 1;
    let mut cuts = vec![];
    let kept = (0..all.len()).rev().find(|&i| !ours(i));
    if kept != Some(last) {
        cuts.push(kept.map_or(open + 1, |i| all[i].1.end)..all[last].1.end);
    }
    cuts.extend((0..kept.unwrap_or(0)).rev().filter(|&i| ours(i)).map(|i| all[i].1.start..all[i + 1].1.start));
    let mut out = text.to_string();
    for cut in cuts {
        out.replace_range(cut, "");
    }
    // The cuts are made in text, so make sure they mean what they should.
    (serde_json::from_str::<Value>(&out).ok()? == json).then_some((out, names, classes))
}

fn names_word(text: &str, word: &str) -> bool {
    let part = |c: char| c.is_alphanumeric() || c == '_';
    text.match_indices(word).any(|(at, _)| !text[..at].ends_with(part) && !text[at + word.len()..].starts_with(part))
}

/// Java or Kotlin without its comments, so that only code counts as using a class.
fn code(text: &str, keep_strings: bool) -> String {
    let mut out = String::new();
    let mut rest = text;
    while let Some(c) = rest.chars().next() {
        let length = if rest.starts_with("//") {
            rest.find(['\r', '\n']).unwrap_or(rest.len())
        } else if let Some(comment) = rest.strip_prefix("/*") {
            out.push(' ');
            comment.find("*/").map_or(rest.len(), |i| i + 4)
        } else {
            // A quoted text may hold what looks like a comment.
            let length = if let Some(block) = rest.strip_prefix("\"\"\"") {
                block.find("\"\"\"").map_or(rest.len(), |i| i + 6)
            } else if c == '"' || c == '\'' {
                let mut escaped = false;
                let end = rest[1..].find(|n| {
                    let ends = !escaped && (n == c || n == '\n');
                    escaped = !escaped && n == '\\';
                    ends
                });
                end.map_or(rest.len(), |i| i + 2)
            } else {
                c.len_utf8()
            };
            if keep_strings || length == c.len_utf8() {
                out.push_str(&rest[..length]);
            } else {
                out.push(' ');
            }
            length
        };
        rest = &rest[length..];
    }
    out
}

/// Only remove a source when it contains one complete declaration of the
/// expected type. Keep unfamiliar syntax, additional types and Kotlin helpers.
fn dedicated(text: &str, simple: &str) -> bool {
    if text.contains(r"\u") {
        return false;
    }
    let stripped = code(text, false);
    let Some((header, body)) = stripped.split_once('{') else { return false };
    let words: Vec<_> = header.split(|c: char| !c.is_alphanumeric() && c != '_' && c != '$').filter(|w| !w.is_empty()).collect();
    let mut types = words.windows(2).filter(|w| matches!(w[0], "class" | "interface" | "enum" | "record" | "object"));
    if types.next().is_none_or(|w| w[1] != simple) || types.next().is_some()
        || words.iter().any(|w| matches!(*w, "fun" | "val" | "var" | "typealias")) {
        return false;
    }
    let mut depth = 1;
    for (i, c) in body.char_indices() {
        if c == '{' {
            depth += 1;
        } else if c == '}' {
            depth -= 1;
            if depth == 0 {
                return body[i + 1..].trim_matches(|c: char| c.is_whitespace() || c == ';').is_empty();
            }
        }
    }
    false
}

fn plan(root: &Path, base: &Path) -> Result<Plan, Error> {
    let mut files = vec![];
    let cache = match os::canonical(base) {
        Ok(path) => path,
        Err(e) if e.kind() == io::ErrorKind::NotFound => base.to_owned(),
        Err(e) => return Err(failed(base)(e)),
    };
    walk(root, &cache, &mut files)?;
    files.sort();
    let has = |file: &Path, extensions: &[&str]| file.extension().and_then(|e| e.to_str()).is_some_and(|e| extensions.contains(&e));
    let mut plan = Plan::default();
    let mut texts: Vec<(PathBuf, String)> = vec![];
    let mut classes = vec![];
    let mut unread = None;
    for file in files {
        if has(&file, &["btadev"]) || (file.parent() == Some(&root.join("btadev-snapshots")) && has(&file, &["png"])) {
            plan.remove.push(file);
            continue;
        }
        if file.metadata().map_err(failed(&file))?.len() > LARGEST {
            if !has(&file, &["png", "jpg", "ogg", "jar", "zip", "mp4"]) {
                unread = Some(file);
            }
            continue;
        }
        let bytes = fs::read(&file).map_err(failed(&file))?;
        let Ok(mut text) = String::from_utf8(bytes) else {
            if has(&file, &["java", "kt", "json", "gradle", "kts"]) {
                unread = Some(file);
            }
            continue;
        };
        if file.file_name().is_some_and(|n| n == "fabric.mod.json")
            && let Some((after, entrypoints, listed)) = without_entrypoints(&text)
        {
            text = after.clone();
            classes.extend(listed);
            plan.edits.push(Edit { file: file.clone(), text: after, entrypoints });
        }
        texts.push((file, text));
    }
    classes.sort();
    classes.dedup();
    let mut removed: Vec<String> = vec![];
    for class in classes {
        let path = class.replace('.', "/");
        let simple = class.rsplit('.').next().unwrap_or(&class);
        let sources: Vec<_> = texts.iter().filter(|(f, _)| has(f, &["java", "kt"]) && f.with_extension("").ends_with(&path)).collect();
        let [(source, contents)] = sources[..] else {
            plan.kept.push(json!({"class": class, "reason": if sources.is_empty() { "no source file of its own" } else { "more than one source file" }}));
            continue;
        };
        if !class.split('.').all(|part| !part.is_empty() && part.chars().all(|c| c.is_alphanumeric() || c == '_' || c == '$'))
            || !dedicated(contents, simple) {
            plan.kept.push(json!({"class": class, "file": source, "reason": "not a single standalone hook declaration"}));
            continue;
        }
        // Providers, reflection, mixins and generated code can name a class
        // in arbitrary resources, including the name of a service file.
        let user = texts.iter().find(|(f, text)| {
            f != source && (f.file_name().is_some_and(|n| names_word(&n.to_string_lossy(), simple))
                || (names_word(text, simple) && (!has(f, &["java", "kt"]) || names_word(&code(text, true), simple))))
        });
        match user.map(|(path, _)| path).or(unread.as_ref()) {
            Some(user) => plan.kept.push(json!({"class": class, "file": source, "reason": format!("possible use in {}", user.display())})),
            None => {
                plan.remove.push(source.clone());
                removed.push(simple.to_string());
            }
        }
    }
    let mentions = |text: &str| text.to_ascii_lowercase().contains("btadev") || removed.iter().any(|class| names_word(text, class));
    plan.mentions = texts.into_iter().filter(|(f, text)| !plan.remove.contains(f) && mentions(text)).map(|(f, _)| f).collect();
    Ok(plan)
}

/// Claim the same byte ranges as the launcher, Gradle and game. A probe
/// alone leaves time for a launch to acquire the lock before deletion.
fn claim_runs(dirs: &[PathBuf], create: bool) -> Result<Vec<fs::File>, Error> {
    let mut locks = vec![];
    for dir in dirs {
        for name in RUN_LOCKS {
            let path = dir.join(name);
            match path.symlink_metadata() {
                Ok(m) if !m.is_file() => return Err(Error::new("clean_failed", format!("invalid lock {}", path.display()))),
                Err(e) if e.kind() == io::ErrorKind::NotFound && !create => continue,
                Err(e) if e.kind() != io::ErrorKind::NotFound => return Err(failed(&path)(e)),
                _ => {}
            }
            let file = os::private_file(fs::File::options().write(true).create(create).truncate(false)).open(&path).map_err(failed(&path))?;
            if !os::lock(&file) {
                return Err(Error::new("busy", format!("a game is using {}. Stop it first. Nothing was removed", dir.display())));
            }
            locks.push(file);
        }
    }
    Ok(locks)
}

fn backup(root: &Path, base: &Path, plan: &Plan) -> Result<Option<PathBuf>, Error> {
    let touched: Vec<&PathBuf> = plan.edits.iter().map(|e| &e.file).chain(&plan.remove).collect();
    if touched.is_empty() {
        return Ok(None);
    }
    let time = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_nanos();
    let project = root.file_name().unwrap_or_default().to_string_lossy();
    let backup = base.join("removed").join(format!("{project}-{time}"));
    // The copies may hold what only the project's own directory protects.
    let around = base.parent().unwrap_or(base);
    fs::create_dir_all(around).map_err(failed(around))?;
    for dir in [base, backup.parent().unwrap()] {
        match os::create_private(dir) {
            Err(e) if e.kind() != io::ErrorKind::AlreadyExists => return Err(failed(dir)(e)),
            _ => {}
        }
    }
    os::create_private(&backup).map_err(failed(&backup))?;
    // Everything is copied before anything changes.
    for file in &touched {
        let relative = file.strip_prefix(root).map_err(|_| Error::new("clean_failed", "backup path outside project"))?;
        let copy = backup.join(relative);
        let parent = copy.parent().unwrap();
        fs::create_dir_all(parent).map_err(failed(parent))?;
        fs::copy(file, &copy).map_err(failed(&copy))?;
    }
    Ok(Some(backup))
}

fn apply(root: &Path, plan: &Plan) -> Result<(), Error> {
    for edit in &plan.edits {
        fs::write(&edit.file, &edit.text).map_err(failed(&edit.file))?;
    }
    for file in &plan.remove {
        fs::remove_file(file).map_err(failed(file))?;
        // Only goes if that was the last file in it.
        if let Some(parent) = file.parent().filter(|p| *p != root) {
            let _ = fs::remove_dir(parent);
        }
    }
    Ok(())
}

pub fn clean(run: &Run, really: bool, with_runs: bool, runs_only: bool) -> Result<Value, Error> {
    let with_runs = with_runs || runs_only;
    let _gate = really.then(|| run.cleanup_gate()).transpose()?;
    let plan = if runs_only { Plan::default() } else { plan(&run.root, run.base())? };
    let runs = if really || with_runs { run.all()? } else { vec![] };
    let mut saved = None;
    if really {
        // Fail early for active games. A backup may take minutes, so check
        // again after copying and before changing any project or run files.
        drop(claim_runs(&runs, false)?);
        saved = backup(&run.root, run.base(), &plan)?;
        if run.all()? != runs {
            return Err(Error::new("busy", "the set of runs changed during cleanup. Nothing was removed"));
        }
        let _locks = claim_runs(&runs, with_runs)?;
        apply(&run.root, &plan)?;
        if with_runs {
            // Windows defers deletion of open files. Keep the handles
            // through removal of the saves, then release them under the
            // external gate so the lock files themselves can be removed.
            #[cfg(windows)]
            {
                for dir in &runs {
                    for entry in fs::read_dir(dir).map_err(failed(dir))? {
                        let entry = entry.map_err(failed(dir))?;
                        if RUN_LOCKS.iter().any(|name| entry.file_name() == *name) {
                            continue;
                        }
                        let path = entry.path();
                        if entry.file_type().map_err(failed(&path))?.is_dir() {
                            fs::remove_dir_all(&path).map_err(failed(&path))?;
                        } else {
                            fs::remove_file(&path).map_err(failed(&path))?;
                        }
                    }
                }
                drop(_locks);
            }
            for dir in &runs {
                fs::remove_dir_all(dir).map_err(failed(dir))?;
            }
        }
    }
    let edits: Vec<Value> = plan.edits.iter().map(|e| json!({"file": e.file, "entrypoints": e.entrypoints})).collect();
    let mut out = json!({"applied": really, "entrypoints": edits, "files": plan.remove, "kept": plan.kept, "mentions": plan.mentions});
    if with_runs {
        out["runs"] = json!(runs);
    }
    if let Some(backup) = saved {
        out["backup"] = json!(backup);
        out["next"] = json!("./gradlew clean build, for a JAR without them");
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_our_entrypoints_go() {
        let wrap = |inner: &str| format!("{{\n\t\"id\": \"a}}\\\"\",\n\t\"entrypoints\": {{{inner}}},\n\t\"version\": \"${{version}}\"\n}}\n");
        let (main, tweaks, tree) = (r#""main": ["a.A"]"#, r#""btadev:tweaks": ["a.T"]"#, r#""btadev:tree": [ {"adapter": "kotlin", "value": "a.P"} ]"#);
        for (before, after) in [
            (format!("\n\t\t{main},\n\t\t{tweaks},\n\t\t{tree}\n\t"), format!("\n\t\t{main}\n\t")),
            (format!("\n\t\t{tweaks},\n\t\t{main},\n\t\t{tree}\n\t"), format!("\n\t\t{main}\n\t")),
            (format!("{tweaks}, {tree}, {main}"), main.to_string()),
            (format!("{tweaks},{tree}"), String::new()),
        ] {
            let (text, names, mut classes) = without_entrypoints(&wrap(&before)).unwrap();
            classes.sort();
            assert_eq!(text, wrap(&after));
            assert_eq!(names.len(), 2);
            assert_eq!(classes, ["a.P", "a.T"]);
        }
        assert!(without_entrypoints(&wrap(main)).is_none());
    }

    #[test]
    fn comments_are_not_code() {
        assert_eq!(code("a // T\nb /* T\n */ c", true), "a \nb   c");
        for kept in [r#"x("http://T", '"', "\\") + T"#, "\"\"\"\n // \" T\"\"\"", "é / T"] {
            assert_eq!(code(kept, true), kept);
        }
    }

    #[test]
    fn cleans_a_project_but_not_what_it_still_uses() {
        let top = std::env::temp_dir().join(format!("btadev-clean-{}", std::process::id()));
        let root = top.join("project");
        let put = |path: &str, text: &str| {
            let file = root.join(path);
            fs::create_dir_all(file.parent().unwrap()).unwrap();
            fs::write(file, text).unwrap();
        };
        let mod_json = r#"{"entrypoints": {"main": ["a.Main"], "btadev:tweaks": ["a.Tweaks", "a.Used"]}}"#;
        put("src/main/resources/fabric.mod.json", mod_json);
        put("src/main/java/a/Main.java", "/** See {@link Tweaks}. */ class Main { Used used; TweaksOther other; }");
        put("src/main/java/a/Tweaks.java", "class Tweaks {}");
        put("src/main/java/a/Used.java", "class Used {}");
        put("checks/one.btadev", "tree");
        put("btadev-snapshots/a.png", "");
        put("snapshots/unrelated.png", "user image");
        put("art/a.png", "");
        put(".mcp.json", r#"{"mcpServers": {"btadev": {}}}"#);

        let plan = plan(&root, &top.join("base")).unwrap();
        assert!(root.join("checks/one.btadev").exists());
        assert_eq!(plan.kept.len(), 1);
        assert_eq!(plan.mentions, [root.join(".mcp.json"), root.join("src/main/java/a/Main.java")]);
        let backup = backup(&root, &top.join("base"), &plan).unwrap().unwrap();
        apply(&root, &plan).unwrap();

        for gone in ["src/main/java/a/Tweaks.java", "checks", "btadev-snapshots"] {
            assert!(!root.join(gone).exists(), "{gone}");
        }
        for stays in ["src/main/java/a/Used.java", "art/a.png", "snapshots/unrelated.png", ".mcp.json"] {
            assert!(root.join(stays).exists(), "{stays}");
        }
        assert_eq!(fs::read_to_string(root.join("src/main/resources/fabric.mod.json")).unwrap(), r#"{"entrypoints": {"main": ["a.Main"]}}"#);
        assert_eq!(fs::read_to_string(backup.join("src/main/resources/fabric.mod.json")).unwrap(), mod_json);
        assert!(backup.join("checks/one.btadev").exists());
        fs::remove_dir_all(top).unwrap();
    }
}
