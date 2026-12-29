//! Exercise the CLI across process boundaries. POSIX locks held by the
//! calling process would be invisible to another thread in a unit test.
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::path::{Path, PathBuf};
use std::process::Command;

struct Project {
    top: PathBuf,
    root: PathBuf,
    cache: PathBuf,
}

impl Project {
    fn new(name: &str) -> Self {
        let top = std::env::temp_dir().join(format!("btadev-{name}-{}", std::process::id()));
        fs::create_dir(&top).unwrap();
        let root = top.join("project");
        fs::create_dir(&root).unwrap();
        let cache = top.join("cache");
        Self { top, root, cache }
    }

    fn put(&self, path: &str, text: &str) -> PathBuf {
        let file = self.root.join(path);
        fs::create_dir_all(file.parent().unwrap()).unwrap();
        fs::write(&file, text).unwrap();
        file
    }

    fn run_dir(&self) -> PathBuf {
        let root = self.root.canonicalize().unwrap();
        let root = root.to_str().unwrap();
        let digest = Sha256::digest(format!("{}\0dev", root.strip_prefix(r"\\?\").unwrap_or(root)));
        self.cache
            .join("runs")
            .join(format!("dev-{}", &format!("{digest:x}")[..12]))
    }

    fn clean(&self, args: &[&str], error: Option<&str>) -> Value {
        let result = Command::new(env!("CARGO_BIN_EXE_btadev"))
            .env("BTADEV_PROJECT", &self.root)
            .env("BTADEV_DIR", &self.cache)
            .env_remove("BTADEV_RUN")
            .arg("clean")
            .args(args)
            .output()
            .unwrap();
        assert_eq!(result.status.success(), error.is_none(), "{result:?}");
        if let Some(code) = error {
            let msg: Value = serde_json::from_slice(&result.stderr).unwrap();
            assert_eq!(msg["error"]["code"], code, "{msg}");
            msg
        } else {
            serde_json::from_slice(&result.stdout).unwrap()
        }
    }
}

impl Drop for Project {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.top);
    }
}

#[test]
fn keeps_mixed_and_indirect_hooks() {
    let p = Project::new("sources");
    p.put(
        "fabric.mod.json",
        r#"{"entrypoints":{"btadev:tweaks":["a.Mixed","a.Provider","a.Reflected","a.More","a.Solo"]}}"#,
    );
    let mixed = p.put("a/Mixed.java", "package a; class Mixed {} class Lamp {}");
    p.put("a/Main.java", "package a; class Main { Lamp lamp; }");
    let provider = p.put("a/Provider.java", "package a; class Provider {}");
    p.put("META-INF/services/a.Service", "a.Provider\n");
    let reflected = p.put("a/Reflected.java", "package a; class Reflected {}");
    p.put("config.properties", "plugin=a.Reflected");
    let more = p.put("a/More.kt", "package a\nobject More {}\nfun helper() = 1");
    let solo = p.put(
        "a/Solo.java",
        r#"package a; /* class Other {} */ class Solo { String s = "}"; }"#,
    );
    assert_eq!(p.clean(&[], None)["kept"].as_array().unwrap().len(), 4);
    assert!(solo.exists());
    p.clean(&["--apply"], None);
    assert!(!solo.exists());
    for file in [mixed, provider, reflected, more] {
        assert!(file.exists(), "{}", file.display());
    }
}

#[test]
fn preserves_nested_projects_backups_and_root() {
    let mut p = Project::new("nested");
    p.cache = p.root.join("inside");
    for marker in ["settings.gradle.kts", ".git", "gradlew"] {
        p.put(&format!("child-{marker}/{marker}"), "");
        p.put(&format!("child-{marker}/test.btadev"), "nested");
    }
    p.put("one.btadev", "original");
    let result = p.clean(&["--apply"], None);
    let copy = Path::new(result["backup"].as_str().unwrap()).join("one.btadev");
    assert!(p.clean(&["--apply"], None)["files"].as_array().unwrap().is_empty());
    p.cache = p.top.join("different");
    assert!(p.clean(&["--apply"], None)["files"].as_array().unwrap().is_empty());
    assert_eq!(fs::read_to_string(copy).unwrap(), "original");
    for marker in ["settings.gradle.kts", ".git", "gradlew"] {
        assert!(p.root.join(format!("child-{marker}/test.btadev")).exists());
    }
    let empty = Project::new("empty");
    empty.put("only.btadev", "check");
    empty.clean(&["--apply"], None);
    assert!(empty.root.is_dir());
}

#[test]
fn invalid_runs_directory_aborts_before_changes() {
    let p = Project::new("invalid");
    let check = p.put("one.btadev", "keep");
    fs::create_dir(&p.cache).unwrap();
    File::create(p.cache.join("runs")).unwrap();
    p.clean(&["--runs-only"], Some("clean_failed"));
    p.clean(&["--apply"], Some("clean_failed"));
    assert!(check.exists());
}

fn hold(path: &Path) -> File {
    let file = File::create(path).unwrap();
    #[cfg(unix)]
    {
        use std::os::fd::AsRawFd;
        let mut lock: libc::flock = unsafe { std::mem::zeroed() };
        lock.l_type = libc::F_WRLCK as _;
        lock.l_whence = libc::SEEK_SET as _;
        assert_eq!(unsafe { libc::fcntl(file.as_raw_fd(), libc::F_SETLK, &lock) }, 0);
    }
    #[cfg(windows)]
    file.try_lock().unwrap();
    file
}

#[test]
fn excludes_launchers_games_builds_and_other_cleaners() {
    let p = Project::new("locked");
    let run = p.run_dir();
    fs::create_dir_all(&run).unwrap();
    let check = p.put("one.btadev", "keep");
    for path in [
        run.join("lock"),
        run.join("launch.lock"),
        run.join("build.lock"),
        p.cache.join("cleanup.lock"),
    ] {
        let _guard = hold(&path);
        for args in [&["--apply"][..], &["--apply", "--runs"], &["--apply", "--runs-only"]] {
            p.clean(args, Some("busy"));
            assert!(check.exists() && run.is_dir());
        }
    }
    p.clean(&["--apply", "--runs-only"], None);
    assert!(check.exists() && !run.exists());
}
