//! Finds the run that belongs to the current checkout. dev.gradle derives the same paths.

use crate::link::Error;
use crate::os;
use sha2::{Digest, Sha256};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};
use std::{env, fs, io};

pub struct Run {
    pub root: PathBuf,
    pub name: String,
    pub dir: PathBuf,
}

fn bad(message: String) -> Error {
    Error::new("bad_run", message)
}

fn project_root() -> Result<PathBuf, Error> {
    if let Some(root) = env::var_os("BTADEV_PROJECT").filter(|r| !r.is_empty()) {
        return os::canonical(Path::new(&root))
            .map_err(|e| bad(format!("BTADEV_PROJECT {}: {e}", Path::new(&root).display())));
    }
    let here = env::current_dir()
        .and_then(|d| os::canonical(&d))
        .map_err(|e| bad(format!("current directory: {e}")))?;
    let find = |names: &[&str]| {
        here.ancestors()
            .find(|d| names.iter().any(|n| d.join(n).is_file()))
            .map(Path::to_path_buf)
    };
    find(&["settings.gradle", "settings.gradle.kts"])
        .or_else(|| find(&["gradlew"]))
        .ok_or_else(|| bad(format!("no Gradle project at or above {}. Run btadev in the checkout or set BTADEV_PROJECT", here.display())))
}

/// The directory name of a checkout's run.
fn directory(root: &Path, name: &str) -> String {
    let mut hash = Sha256::new();
    hash.update(os::path_bytes(root));
    hash.update([0]);
    hash.update(name.as_bytes());
    let id: String = hash.finalize().iter().take(6).map(|b| format!("{b:02x}")).collect();
    format!("{name}-{id}")
}

impl Run {
    pub fn find() -> Result<Run, Error> {
        Run::named(None)
    }

    /// The run of this name, or without one BTADEV_RUN's.
    pub fn named(name: Option<&str>) -> Result<Run, Error> {
        let root = project_root()?;
        let name = name.map(String::from).or_else(|| env::var("BTADEV_RUN").ok().filter(|n| !n.is_empty())).unwrap_or("dev".into());
        let short = (1..=24).contains(&name.len()) && name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
        if !short {
            return Err(bad(format!("run name {name:?} must be 1 to 24 letters, digits, - or _")));
        }
        let base = match env::var_os("BTADEV_DIR").filter(|d| !d.is_empty()) {
            // Windows also takes slashes, and would show a mixture.
            Some(dir) => Path::new(&dir).components().collect(),
            None => PathBuf::from(os::home().ok_or_else(|| bad("neither BTADEV_DIR nor a home directory is set".into()))?).join(".cache").join("btadev"),
        };
        if !base.is_absolute() {
            return Err(bad(format!("BTADEV_DIR {} must be an absolute path", base.display())));
        }
        let dir = base.join("runs").join(directory(&root, &name));
        Ok(Run { root, name, dir })
    }

    /// Where btadev keeps everything, BTADEV_DIR or ~/.cache/btadev.
    pub fn base(&self) -> &Path {
        self.dir.ancestors().nth(2).unwrap()
    }

    /// The directories of every run this checkout has had, whatever its name.
    pub fn all(&self) -> Result<Vec<PathBuf>, Error> {
        let runs = self.base().join("runs");
        let failed = |e| Error::new("clean_failed", format!("{}: {e}", runs.display()));
        match runs.symlink_metadata() {
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(vec![]),
            Err(e) => return Err(failed(e)),
            Ok(m) if !m.is_dir() => return Err(failed(io::Error::other("expected a runs directory, not a link or file"))),
            _ => {}
        }
        let mut dirs = vec![];
        for entry in runs.read_dir().map_err(failed)? {
            let entry = entry.map_err(failed)?;
            let filename = entry.file_name();
            let Some((name, _)) = filename.to_str().and_then(|n| n.rsplit_once('-')) else { continue };
            if filename == *directory(&self.root, name) {
                if !entry.file_type().map_err(failed)?.is_dir() {
                    return Err(failed(io::Error::other(format!("invalid run directory {}", entry.path().display()))));
                }
                if self.root.starts_with(os::canonical(&entry.path()).map_err(failed)?) {
                    return Err(failed(io::Error::other("run contains the project")));
                }
                dirs.push(entry.path());
            }
        }
        dirs.sort();
        Ok(dirs)
    }

    /// Serialize cleanup with the short interval between opening and claiming a
    /// run lock. The gate lives outside the directories cleanup can remove.
    pub fn cleanup_gate(&self) -> Result<CleanupGate, Error> {
        // POSIX record locks are process-wide and closing another descriptor
        // releases them. Serialize callers within the same MCP server as well.
        static LOCAL: Mutex<()> = Mutex::new(());
        let local = LOCAL.lock().unwrap_or_else(|e| e.into_inner());
        let path = self.base().join("cleanup.lock");
        let failed = |e| Error::new("clean_failed", format!("{}: {e}", path.display()));
        let base = self.base();
        fs::create_dir_all(base.parent().unwrap_or(base)).map_err(failed)?;
        if let Err(e) = os::create_private(base)
            && e.kind() != io::ErrorKind::AlreadyExists {
            return Err(failed(e));
        }
        let file = os::private_file(fs::File::options().write(true).create(true).truncate(false)).open(&path).map_err(failed)?;
        if !os::lock(&file) {
            return Err(Error::new("busy", "another launch or cleanup is in progress"));
        }
        Ok(CleanupGate { _file: file, _local: local })
    }

    pub fn socket(&self) -> PathBuf {
        self.dir.join("sock")
    }

    /// The socket is only trusted inside a directory nobody else can enter. False if there is no run yet.
    pub fn check(&self) -> Result<bool, Error> {
        if let Err(e) = self.dir.symlink_metadata() {
            if e.kind() == io::ErrorKind::NotFound {
                return Ok(false);
            }
            return Err(bad(format!("{}: {e}", self.dir.display())));
        }
        if !os::is_private(&self.dir).map_err(|e| bad(format!("{}: {e}", self.dir.display())))? {
            return Err(bad(format!("{} must be a directory only you can access", self.dir.display())));
        }
        if self.socket().as_os_str().len() > 107 {
            return Err(bad(format!("{} is too long for a socket, set a shorter BTADEV_DIR", self.socket().display())));
        }
        Ok(true)
    }

    pub fn not_running(&self) -> Error {
        Error::new(
            "not_running",
            format!("no game is running for {} (run {}, {}). `btadev start` starts one", self.root.display(), self.name, self.dir.display()),
        )
    }
}

pub struct CleanupGate {
    _file: fs::File,
    _local: MutexGuard<'static, ()>,
}
