//! Ordinary files live under <pool>/<account>/..., never under a request-supplied path.
use super::*;
use anyhow::Context;
use rusqlite::Transaction;
use std::collections::HashSet;
use std::io::Write;
use std::path::Path as FsPath;

pub fn valid(name: &str) -> Result<()> {
    let device = name
        .split('.')
        .next()
        .unwrap_or("")
        .trim_end()
        .to_ascii_uppercase();
    ensure!(
        !name.trim().is_empty()
            && !name.ends_with(['.', ' '])
            && name.len() <= 255
            && !name.contains(['/', '\\', ':', '<', '>', '"', '|', '?', '*'])
            && !name.chars().any(char::is_control)
            && !name.eq_ignore_ascii_case(".qiyun")
            && !matches!(
                device.as_str(),
                "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$"
            )
            && !["COM", "LPT"]
                .iter()
                .any(|p| device
                    .strip_prefix(p)
                    .is_some_and(|v| v.chars().count() == 1 && "0123456789¹²³".contains(v))),
        Client("文件名不适用于磁盘，请检查长度、保留名称和特殊字符")
    );
    Ok(())
}
pub fn plain(path: &FsPath) -> Result<Option<fs::Metadata>> {
    let meta = match fs::symlink_metadata(path) {
        Ok(m) => m,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(e.into()),
    };
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        ensure!(
            meta.file_attributes() & 0x400 == 0,
            if crate::english_console() {
                format!("Reparse point rejected: {}", path.display())
            } else {
                format!("拒绝重解析点 {}", path.display())
            }
        );
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        ensure!(
            !meta.is_file() || meta.nlink() == 1,
            if crate::english_console() {
                format!("Multiple hard links rejected: {}", path.display())
            } else {
                format!("拒绝多重硬链接 {}", path.display())
            }
        );
    }
    ensure!(
        meta.is_dir() || meta.is_file(),
        if crate::english_console() {
            format!("Symlink or special file rejected: {}", path.display())
        } else {
            format!("拒绝符号链接或特殊文件 {}", path.display())
        }
    );
    Ok(Some(meta))
}

// Validate each ancestor, including junctions. No implicit creation on reads.
pub fn checked(base: &FsPath, rel: &FsPath, make_dirs: bool) -> Result<PathBuf> {
    ensure!(
        plain(base)?.is_some_and(|v| v.is_dir()),
        if crate::english_console() {
            format!("Storage unavailable: {}", base.display())
        } else {
            format!("存储目录不可用 {}", base.display())
        }
    );
    let mut path = base.to_path_buf();
    let mut parts = rel.components().peekable();
    while let Some(part) = parts.next() {
        let std::path::Component::Normal(name) = part else {
            bail!("目录越界")
        };
        let s = name.to_str().context("需要 UTF-8 文件名")?;
        if s != ".qiyun" || path != base {
            valid(s)?;
        }
        path.push(name);
        let meta = plain(&path)?;
        if make_dirs || parts.peek().is_some() {
            match meta {
                Some(m) => ensure!(
                    m.is_dir(),
                    if crate::english_console() {
                        format!("Folder conflicts with file {}", path.display())
                    } else {
                        format!("目录与文件冲突 {}", path.display())
                    }
                ),
                None if make_dirs => fs::create_dir(&path)?,
                _ => (),
            }
        }
    }
    Ok(path)
}
pub fn prepare(base: &FsPath) -> Result<PathBuf> {
    let dir = checked(base, FsPath::new(".qiyun"), true)?;
    for name in ["sealed", "trash", "uploads", "thumb", "journal"] {
        checked(&dir, FsPath::new(name), true)?;
    }
    Ok(dir)
}
// Keep disposable SQLite sort files out of account trees. Never follow
// a pre-existing link or silently change permissions on an operator's path.
#[cfg(unix)]
pub fn sqlite_temp(meta: &FsPath) -> Result<()> {
    use std::os::unix::fs::DirBuilderExt;
    let path = meta.join("tmp");
    match plain(&path)? {
        Some(m) => ensure!(m.is_dir(), "Invalid SQLite temporary directory"),
        None => fs::DirBuilder::new().mode(0o700).create(&path)?,
    }
    let probe = path.join(random());
    fs::File::create_new(&probe).context("SQLite temporary directory is not writable")?;
    fs::remove_file(probe)?;
    Ok(())
}
pub fn lock(path: &FsPath) -> Result<fs::File> {
    plain(path)?;
    let file = fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(false)
        .open(path)?;
    fs2::FileExt::try_lock_exclusive(&file).map_err(|_| anyhow::anyhow!("该数据目录已在使用"))?;
    Ok(file)
}
pub fn account(app: &App, name: &str) -> Result<()> {
    valid(name)?;
    for base in app.pools.values() {
        checked(base, FsPath::new(name), true)?;
        ensure!(
            fs::read_dir(base)?.any(|e| e.is_ok_and(|f| f.file_name() == name)),
            Client("账号目录与已有名称冲突")
        );
    }
    Ok(())
}
pub fn relative(c: &Connection, id: &str) -> Result<PathBuf> {
    let mut cursor = id.to_owned();
    let mut seen = HashSet::new();
    let mut names = Vec::new();
    let mut owner = None;
    let mut stmt = c.prepare_cached("SELECT uid,parent,name FROM files WHERE id=?")?;
    while !cursor.is_empty() {
        ensure!(
            seen.insert(cursor.clone()) && seen.len() <= 256,
            "索引有循环或层级过深"
        );
        let (uid, parent, name): (i64, String, String) =
            stmt.query_row([&cursor], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?;
        ensure!(owner.is_none_or(|v| uid == v), "跨账号路径");
        owner = Some(uid);
        valid(&name).with_context(|| {
            if crate::english_console() {
                format!("Incompatible name {name:?}")
            } else {
                format!("不兼容的名称 {name:?}")
            }
        })?;
        names.push(name);
        cursor = parent;
    }
    let user: String = c.query_row(
        "SELECT name FROM users WHERE id=?",
        [owner.context("缺少账号")?],
        |r| r.get(0),
    )?;
    valid(&user)?;
    let mut rel = PathBuf::from(user);
    rel.extend(names.iter().rev());
    Ok(rel)
}
pub fn pool_of(c: &Connection, id: &str) -> Result<String> {
    Ok(
        c.query_row("SELECT pool FROM locations WHERE file=?", [id], |r| {
            r.get(0)
        })
        .optional()?
        .unwrap_or_else(|| "local".into()),
    )
}
pub fn key(id: &str) -> Result<()> {
    ensure!(
        id.len() == 64 && id.bytes().all(|b| b.is_ascii_hexdigit()),
        Client("无效对象编号")
    );
    Ok(())
}
pub fn location(c: &Connection, id: &str) -> Result<PathBuf> {
    key(id)?;
    let (ready, trash, kind): (i64, i64, String) =
        c.query_row("SELECT ready,trash,kind FROM files WHERE id=?", [id], |r| {
            Ok((r.get(0)?, r.get(1)?, r.get(2)?))
        })?;
    ensure!(ready != 2, Client("文件已在磁盘上移除，请重新扫描"));
    let private = if ready == 0 {
        "uploads"
    } else if trash != 0 {
        "trash"
    } else if kind == "sealed" {
        "sealed"
    } else {
        return relative(c, id);
    };
    Ok(PathBuf::from(".qiyun").join(private).join(id))
}
pub fn blob(app: &App, c: &Connection, id: &str) -> Result<PathBuf> {
    checked(app.pool(&pool_of(c, id)?)?, &location(c, id)?, false)
}
pub fn make_folder(app: &App, c: &Connection, id: &str) -> Result<()> {
    let path = relative(c, id)?;
    checked(app.pool("local")?, &path, true)?;
    Ok(())
}

#[cfg(windows)]
fn rename(src: &FsPath, dst: &FsPath) -> std::io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn MoveFileExW(old: *const u16, new: *const u16, flags: u32) -> i32;
    }
    let wide = |p: &FsPath| {
        p.as_os_str()
            .encode_wide()
            .chain(Some(0))
            .collect::<Vec<_>>()
    };
    let full = |p: &FsPath| -> std::io::Result<PathBuf> {
        Ok(p.parent()
            .ok_or(std::io::ErrorKind::InvalidInput)?
            .canonicalize()?
            .join(p.file_name().ok_or(std::io::ErrorKind::InvalidInput)?))
    };
    let (a, b) = (wide(&full(src)?), wide(&full(dst)?));
    // No MOVEFILE_REPLACE_EXISTING: never replace a file dropped in by another writer.
    if unsafe { MoveFileExW(a.as_ptr(), b.as_ptr(), 8) } == 0 {
        Err(std::io::Error::last_os_error())
    } else {
        Ok(())
    }
}
#[cfg(target_os = "linux")]
fn rename(src: &FsPath, dst: &FsPath) -> std::io::Result<()> {
    use std::{ffi::CString, os::unix::ffi::OsStrExt};
    let a = CString::new(src.as_os_str().as_bytes())?;
    let b = CString::new(dst.as_os_str().as_bytes())?;
    let rc = unsafe {
        libc::syscall(
            libc::SYS_renameat2,
            libc::AT_FDCWD,
            a.as_ptr(),
            libc::AT_FDCWD,
            b.as_ptr(),
            libc::RENAME_NOREPLACE,
        )
    };
    if rc == 0 {
        Ok(())
    } else {
        Err(std::io::Error::last_os_error())
    }
}
#[cfg(target_os = "macos")]
fn rename(src: &FsPath, dst: &FsPath) -> std::io::Result<()> {
    use std::{ffi::CString, os::unix::ffi::OsStrExt};
    let a = CString::new(src.as_os_str().as_bytes())?;
    let b = CString::new(dst.as_os_str().as_bytes())?;
    // Like RENAME_NOREPLACE, this fails atomically if another process created dst.
    if unsafe { libc::renamex_np(a.as_ptr(), b.as_ptr(), libc::RENAME_EXCL) } == 0 {
        Ok(())
    } else {
        Err(std::io::Error::last_os_error())
    }
}
#[cfg(not(any(target_os = "linux", target_os = "macos", windows)))]
fn rename(_src: &FsPath, _dst: &FsPath) -> std::io::Result<()> {
    Err(std::io::Error::other("当前平台不支持无覆盖移动"))
}
#[cfg(all(test, any(target_os = "macos", target_os = "linux", windows)))]
#[test]
fn move_preserves_existing_destination() -> std::io::Result<()> {
    let dir = std::env::temp_dir().join(crate::random());
    fs::create_dir(&dir)?;
    let src = dir.join("incoming");
    let dst = dir.join("original");
    fs::write(&src, b"new")?;
    fs::write(&dst, b"old")?;
    assert!(rename(&src, &dst).is_err());
    assert_eq!(fs::read(&dst)?, b"old");
    fs::remove_file(&dst)?;
    rename(&src, &dst)?;
    assert_eq!(fs::read(&dst)?, b"new");
    fs::remove_file(dst)?;
    fs::remove_dir(dir)
}

pub fn sync_dir(dir: &FsPath) -> Result<()> {
    #[cfg(unix)]
    fs::File::open(dir)?.sync_all()?;
    #[cfg(not(unix))]
    let _ = dir;
    Ok(())
}

#[derive(serde::Serialize, serde::Deserialize)]
struct Step {
    pool: String,
    from: PathBuf,
    to: PathBuf,
}
impl Step {
    fn apply(&self, app: &App, reverse: bool) -> Result<()> {
        let base = app.pool(&self.pool)?;
        let (from, to) = if reverse {
            (&self.to, &self.from)
        } else {
            (&self.from, &self.to)
        };
        let src = checked(base, from, false)?;
        let dst = checked(base, to, false)?;
        if reverse && plain(&src)?.is_none() && plain(&dst)?.is_some() {
            return Ok(());
        }
        ensure!(
            plain(&dst)?.is_none(),
            Client("磁盘上已存在同名文件，请重新扫描后再试")
        );
        checked(base, to.parent().context("目标路径无效")?, true)?;
        rename(&src, &dst).with_context(|| {
            if crate::english_console() {
                format!("Failed to move {} to {}", src.display(), dst.display())
            } else {
                format!("移动 {} 到 {} 失败", src.display(), dst.display())
            }
        })?;
        Ok(())
    }
    fn sync(&self, app: &App) -> Result<()> {
        let base = app.pool(&self.pool)?;
        sync_dir(base.join(&self.to).parent().unwrap())?;
        sync_dir(base.join(&self.from).parent().unwrap())
    }
}

#[derive(Default)]
pub struct Moves(Vec<Step>);
impl Moves {
    pub fn plan(&mut self, app: &App, c: &Connection, id: &str, old: PathBuf) -> Result<()> {
        let new = location(c, id)?;
        if new == old {
            return Ok(());
        }
        let is_dir = c.has("SELECT 1 FROM files WHERE id=? AND kind='folder'", [id])?;
        let owner = pool_of(c, id)?;
        let start = self.0.len();
        for (pool, base) in app.pools.iter() {
            if !is_dir && pool != &owner {
                if !new.starts_with(".qiyun") {
                    ensure!(
                        plain(&checked(base, &new, false)?)?.is_none(),
                        Client("其他存储池已有同名文件")
                    );
                }
                continue;
            }
            let src = checked(base, &old, false)?;
            let Some(meta) = plain(&src)? else { continue };
            ensure!(
                meta.is_dir() == is_dir,
                Client("磁盘项类型已改变，请重新扫描")
            );
            if is_dir && new.starts_with(".qiyun/trash") {
                ensure!(
                    fs::read_dir(&src)?.next().is_none(),
                    Client("磁盘目录非空，请重新扫描")
                );
            }
            let dst = checked(base, &new, false)?;
            ensure!(
                plain(&dst)?.is_none(),
                Client("磁盘存在同名项，请先重新扫描")
            );
            self.0.push(Step {
                pool: pool.clone(),
                from: old.clone(),
                to: new.clone(),
            });
        }
        ensure!(self.0.len() > start, Client("找不到磁盘原件，请重新扫描"));
        Ok(())
    }

    // Write intent first. A SQLite marker in the same transaction distinguishes a
    // committed move from a crash before commit. All writers use BEGIN IMMEDIATE.
    pub fn commit(self, app: &App, tx: Transaction<'_>) -> Result<()> {
        self.commit_inner(app, tx, false)
    }
    // Only independent, newly staged files can share directory barriers.
    // Directory moves and existing mutations keep their original ordering.
    pub fn commit_batch(self, app: &App, tx: Transaction<'_>) -> Result<()> {
        self.commit_inner(app, tx, true)
    }
    fn commit_inner(self, app: &App, tx: Transaction<'_>, batch: bool) -> Result<()> {
        if self.0.is_empty() {
            tx.commit()?;
            return Ok(());
        }
        // File fsync alone does not guarantee that the staging names survive
        // a crash. Persist the shared source directory before publishing intent.
        if batch {
            let step = &self.0[0];
            let base = app.pool(&step.pool)?;
            let stage = base.join(step.from.parent().context("missing stage directory")?);
            sync_dir(&stage)?;
            sync_dir(stage.parent().context("missing storage directory")?)?;
        }
        let nonce = random();
        let dir = app.root.join("journal");
        let log = dir.join(&nonce);
        let tmp = dir.join(format!("{nonce}.tmp"));
        let mut f = fs::File::create_new(&tmp)?;
        f.write_all(&serde_json::to_vec(&self.0)?)?;
        f.sync_all()?;
        drop(f);
        rename(&tmp, &log)?;
        sync_dir(&dir)?;
        #[cfg(test)]
        crash_tests::interrupt("intent");
        app.storage.reap(&tx)?;
        tx.execute("INSERT INTO fs_commits VALUES(?)", [&nonce])?;
        let mut done = 0;
        let result = (|| -> Result<()> {
            let mut dirs = HashSet::new();
            for step in &self.0 {
                step.apply(app, false)?;
                #[cfg(test)]
                crash_tests::interrupt("first-rename");
                done += 1;
                if batch {
                    let base = app.pool(&step.pool)?;
                    dirs.insert(base.join(step.from.parent().unwrap()));
                    for ancestor in step.to.parent().unwrap().ancestors() {
                        dirs.insert(base.join(ancestor));
                    }
                } else {
                    step.sync(app)?;
                }
            }
            // Persist new nested directories as well as both ends of each rename.
            let mut dirs: Vec<_> = dirs.into_iter().collect();
            dirs.sort_by_key(|p| std::cmp::Reverse(p.components().count()));
            for dir in dirs {
                sync_dir(&dir)?;
            }
            #[cfg(test)]
            crash_tests::interrupt("directories");
            tx.commit()?;
            #[cfg(test)]
            crash_tests::interrupt("committed");
            Ok(())
        })();
        if let Err(e) = result {
            for step in self.0[..done].iter().rev() {
                step.apply(app, true)?;
                step.sync(app)?;
            }
            fs::remove_file(&log)?;
            sync_dir(&dir)?;
            return Err(e);
        }
        if fs::remove_file(&log).is_ok() && sync_dir(&dir).is_ok() {
            app.storage.retire(nonce);
            #[cfg(test)]
            crash_tests::interrupt("retired");
        }
        Ok(())
    }
}
#[cfg(test)]
#[path = "storage_crash.rs"]
mod crash_tests;

pub fn recover(app: &App, c: &Connection) -> Result<()> {
    let dir = app.root.join("journal");
    for entry in fs::read_dir(&dir)? {
        let e = entry?;
        let name = e
            .file_name()
            .into_string()
            .map_err(|_| anyhow::anyhow!("异常日志名"))?;
        if name.ends_with(".tmp") {
            continue;
        }
        key(&name)?;
        if !c.has("SELECT 1 FROM fs_commits WHERE id=?", [&name])? {
            let steps: Vec<Step> = serde_json::from_slice(&fs::read(e.path())?)?;
            for step in steps.iter().rev() {
                // An untouched batch item can still have its private staged
                // source and no destination directory. Never move an external
                // file into a stage that is already occupied.
                if step.from.parent() == Some(FsPath::new(".qiyun/batches")) {
                    let src = checked(app.pool(&step.pool)?, &step.from, false)?;
                    if plain(&src)?.is_some() {
                        sync_dir(src.parent().unwrap())?;
                        continue;
                    }
                }
                step.apply(app, true)?;
                step.sync(app)?;
            }
        }
        fs::remove_file(e.path())?;
    }
    sync_dir(&dir)?;
    c.execute("DELETE FROM fs_commits", [])?;
    Ok(())
}

pub fn open(base: &FsPath) -> Result<(App, Vec<fs::File>)> {
    let pools = ops::pools(base)?;
    let mut locks = vec![];
    for dir in pools.values() {
        let meta = prepare(dir)?;
        locks.push(lock(&meta.join(".lock"))?);
        plain(&meta.join("index.db"))?;
    }
    let state = App {
        storage: Arc::new(storage::Storage::new()),
        pools: Arc::new(pools),
        root: base.join(".qiyun"),
        passwords: Arc::new(Semaphore::new(if router_mode() { 1 } else { 2 })),
        images: Arc::new(Semaphore::new(adaptive::policy().slots)),
        covers: Arc::default(),
        transfers: Arc::new(Semaphore::new(if router_mode() { 6 } else { 16 })),
    };
    Ok((state, locks))
}
