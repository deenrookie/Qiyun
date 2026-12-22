//! Offline, copy-only upgrade. Never claim a pre-existing destination.
use super::*;
use anyhow::Context;
use native::{checked, plain};
use std::path::Path as FsPath;

pub fn run(base: &FsPath, dest: &FsPath) -> Result<()> {
    ensure!(
        dest.is_absolute() && plain(dest)?.is_none(),
        "迁移需要一个尚不存在的绝对路径"
    );
    let old_db = checked(base, FsPath::new("index.db"), false)?;
    ensure!(old_db.is_file(), "找不到旧库 index.db");
    let _lock = native::lock(&base.join(".lock"))?;
    let parent = dest.parent().context("目标不能为根目录")?.canonicalize()?;
    ensure!(
        !parent.starts_with(base.canonicalize()?),
        "目标不能在旧库内"
    );
    let extra: ops::Pools =
        serde_json::from_str(&env::var("QIYUN_POOLS").unwrap_or_else(|_| "{}".into()))?;
    for dir in extra.values() {
        ensure!(
            dir.is_absolute() && dir.is_dir() && plain(&dir.join("qiyun-files"))?.is_none(),
            "请确认扩展池已挂载且 qiyun-files 尚不存在"
        );
        ensure!(
            !parent.starts_with(dir.join("qiyun-objects")),
            "不能写入旧池"
        );
    }
    let source = Connection::open_with_flags(old_db, rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY)?;
    ensure!(
        source.query_row("PRAGMA integrity_check", [], |r| r.get::<_, String>(0))? == "ok",
        "旧数据库异常"
    );
    fs::create_dir(dest)?;
    let meta = native::prepare(dest)?;
    let marker = meta.join("incomplete");
    fs::File::create_new(&marker)?.sync_all()?;
    native::sync_dir(&meta)?;
    let (app, _locks) = native::open(dest)?;
    let target = meta.join("index.db");
    source.execute(
        "VACUUM INTO ?",
        [target.to_str().context("目标需要 UTF-8")?],
    )?;
    let c = app.db()?;
    c.execute_batch("DROP INDEX IF EXISTS names;")?;
    c.execute_batch(include_str!("schema.sql"))?;
    ensure!(
        c.has("SELECT 1 FROM users WHERE admin=1", [])?,
        "没有可用的管理员账号"
    );
    for user in studio::items(&c, "SELECT name FROM users", [])? {
        native::account(&app, strval(&user, "name"))?;
    }
    app.pool(&app.current(&c)?)?;
    let mut dirs = 0;
    let mut count = 0;
    let mut bytes = 0;
    for row in studio::items(
        &c,
        "SELECT id,kind,ready,hash,size FROM files ORDER BY rowid",
        [],
    )? {
        let id = strval(&row, "id");
        let pool = native::pool_of(&c, id)?;
        let base_new = app.pool(&pool)?;
        let rel = native::location(&c, id)?;
        if row["kind"] == "folder" {
            checked(base_new, &rel, true)?;
            dirs += 1;
            continue;
        }
        let old = if pool == "local" {
            base.join("objects")
        } else {
            extra[&pool].join("qiyun-objects")
        };
        let src = checked(&old, FsPath::new(id), false)?;
        let ready = row["ready"] == 1;
        if !ready && plain(&src)?.is_none() {
            continue;
        }
        let mut input = fs::File::open(&src).with_context(|| {
            if crate::english_console() {
                format!("Unreadable original {id}")
            } else {
                format!("旧原件不可读 {id}")
            }
        })?;
        let m = input.metadata()?;
        let size = row["size"].as_u64().context("无效大小")?;
        ensure!(
            if ready {
                m.len() == size
            } else {
                m.len() <= size
            },
            if crate::english_console() {
                format!("Size mismatch {id}")
            } else {
                format!("大小异常 {id}")
            }
        );
        checked(base_new, rel.parent().context("无效相对路径")?, true)?;
        let dst = checked(base_new, &rel, false)?;
        let mut out = fs::File::create_new(&dst).with_context(|| {
            if crate::english_console() {
                format!("Cannot create destination {}", dst.display())
            } else {
                format!("无法创建目标 {}", dst.display())
            }
        })?;
        let n = std::io::copy(&mut input, &mut out)?;
        if let Ok(time) = m.modified() {
            out.set_modified(time)?;
        }
        out.sync_all()?;
        drop(out);
        native::sync_dir(dst.parent().unwrap())?;
        let hash = library::checksum(fs::File::open(&src)?)?;
        ensure!(
            m.len() == n
                && (!ready || hash == row["hash"])
                && hash == library::checksum(fs::File::open(&dst)?)?,
            if crate::english_console() {
                format!("Checksum failed {id}")
            } else {
                format!("摘要校验失败 {id}")
            }
        );
        count += 1;
        bytes += n;
    }
    library::verify(&app, &c)?;
    c.execute_batch("PRAGMA wal_checkpoint(TRUNCATE)")?;
    drop(c);
    fs::remove_file(marker)?;
    native::sync_dir(&meta)?;
    if crate::english_console() {
        println!(
            "Migrated and verified {count} files, {bytes} bytes, {dirs} folders. Old library kept. Set QIYUN_DATA to {}",
            dest.display()
        );
    } else {
        println!(
            "已迁移并逐个校验 {count} 个文件，{bytes} 字节，{dirs} 个目录。旧库保留。请将 QIYUN_DATA 设为 {}",
            dest.display()
        );
    }
    Ok(())
}
