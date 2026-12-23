//! Small files only. The wire format is a big-endian u32 manifest length,
//! a JSON array of descriptors, then their uncompressed bytes in order.
//! No SQLite write lock is held while waiting for the client.
use super::*;
use futures_util::{StreamExt, TryStreamExt, stream};
use rusqlite::TransactionBehavior::Immediate;
use std::{
    io,
    path::Path as FsPath,
    time::{Duration, Instant},
};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio_util::io::StreamReader;

const MIB: u64 = 1024 * 1024;
const MAX_FILES: usize = 32;
const DIR: &str = ".qiyun/batches";
static WAKE: tokio::sync::Notify = tokio::sync::Notify::const_new();
static FULL_SLOTS: Semaphore = Semaphore::const_new(2);
static SLOT: Semaphore = Semaphore::const_new(1);

#[derive(serde::Deserialize, serde::Serialize)]
#[serde(deny_unknown_fields)]
struct Entry {
    name: String,
    size: u64,
    #[serde(default)]
    modified: i64,
    #[serde(default)]
    parent: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    folders: Option<Vec<String>>,
    #[serde(default)]
    sha256: String,
    // The preceding descriptor is the still from the same Photos asset.
    #[serde(default)]
    paired: bool,
    // Web picker operation ID. A new selection may intentionally repeat a file.
    #[serde(default)]
    key: String,
}

fn hex(s: &str) -> bool {
    s.len() == 64
        && s.bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
}
fn validate(items: &[Entry]) -> Result<u64> {
    ensure!(
        (1..=MAX_FILES).contains(&items.len()),
        Client("每批限 1 至 32 项")
    );
    let mut total = 0;
    let mut keys = std::collections::HashSet::new();
    for (i, e) in items.iter().enumerate() {
        native::valid(&e.name)?;
        ensure!(e.size <= 4 * MIB, Client("请使用分块上传"));
        if e.paired {
            ensure!(
                i > 0
                    && e.size > 0
                    && e.folders.is_some()
                    && media::format(&e.name).1 == "video/quicktime",
                Client("备份参数错误")
            );
            let still = &items[i - 1];
            ensure!(
                still.folders == e.folders
                    && still.size > 0
                    && !still.paired
                    && media::format(&still.name).0 == "image",
                Client("备份参数错误")
            );
        } else {
            ensure!(
                media::format(&e.name).0 != "video",
                Client("请使用分块上传")
            );
        }
        if let Some(folders) = &e.folders {
            ensure!(
                e.key.is_empty() && e.parent.is_empty() && folders.len() <= 64 && hex(&e.sha256),
                Client("备份参数错误")
            );
            for f in folders {
                native::valid(f)?;
            }
        } else {
            ensure!(
                hex(&e.key)
                    && keys.insert(&e.key)
                    && (e.parent.is_empty() || hex(&e.parent))
                    && (e.sha256.is_empty() || hex(&e.sha256)),
                Client("上传参数错误")
            );
        }
        total += e.size;
    }
    ensure!(total <= 16 * MIB, Client("每批最多 16 MiB"));
    Ok(total)
}

struct Staging {
    folder: PathBuf,
    names: Vec<String>,
}
impl Drop for Staging {
    fn drop(&mut self) {
        for name in &self.names {
            let _ = fs::remove_file(self.folder.join(name));
        }
    }
}

// Only our own random stage names, never the resumable uploads directory.
// Called after move journal recovery, with storage exclusivity held.
pub fn recover(app: &App) -> Result<()> {
    for base in app.pools.values() {
        let dir = native::checked(base, FsPath::new(DIR), true)?;
        for entry in fs::read_dir(dir)? {
            let entry = entry?;
            if entry.file_type()?.is_file() && entry.file_name().to_str().is_some_and(hex) {
                fs::remove_file(entry.path())?;
            }
        }
    }
    Ok(())
}

pub async fn upload(
    State(app): State<App>,
    headers: HeaderMap,
    body: axum::body::Body,
) -> Response {
    if !headers.contains_key("x-qiyun") {
        return StatusCode::FORBIDDEN.into_response();
    }
    let slots = if router_mode() { &SLOT } else { &FULL_SLOTS };
    let Ok(slot) = tokio::time::timeout(Duration::from_secs(10), slots.acquire()).await else {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({"error":"上传繁忙，请重试"})),
        )
            .into_response();
    };
    let permit = slot.expect("permanent upload semaphore");
    let result =
        tokio::time::timeout(Duration::from_secs(180), receive(&app, &headers, body)).await;
    let (owner, pool, items, stage, disk) = match result {
        Ok(Ok(batch)) => batch,
        Ok(Err(e)) => return error(e),
        Err(_) => return StatusCode::REQUEST_TIMEOUT.into_response(),
    };
    tokio::task::spawn_blocking(move || {
        let _hold = (permit, disk);
        commit(&app, &headers, owner, pool, items, stage)
    })
    .await
    .map_err(anyhow::Error::from)
    .and_then(|r| r)
    .map(IntoResponse::into_response)
    .unwrap_or_else(error)
}

async fn receive(
    app: &App,
    h: &HeaderMap,
    body: axum::body::Body,
) -> Result<(
    i64,
    String,
    Vec<Entry>,
    Staging,
    tokio::sync::OwnedSemaphorePermit,
)> {
    let state = app.clone();
    let headers = h.clone();
    let (owner, pool) = tokio::task::spawn_blocking(move || -> Result<_> {
        let c = state.db()?;
        Ok((auth(&c, &headers)?.id, state.current(&c)?))
    })
    .await??;
    let mut stream = StreamReader::new(body.into_data_stream().map_err(io::Error::other));
    let len = stream
        .read_u32()
        .await
        .map_err(|_| Client("上传清单不完整"))? as usize;
    ensure!((1..=65536).contains(&len), Client("上传清单过大"));
    let mut bytes = vec![0; len];
    stream
        .read_exact(&mut bytes)
        .await
        .map_err(|_| Client("上传清单不完整"))?;
    let mut items: Vec<Entry> =
        serde_json::from_slice(&bytes).map_err(|_| Client("无效上传清单"))?;
    let total = validate(&items)?;
    if let Some(length) = h.get("content-length") {
        ensure!(
            length.to_str()?.parse::<u64>()? == total + len as u64 + 4,
            Client("上传长度不一致")
        );
    }
    let root = app.pool(&pool)?;
    let folder = native::checked(root, FsPath::new(DIR), false)?;
    ensure!(
        fs2::available_space(root)? > total + MIB,
        Client("可用空间不足")
    );
    let mut stage = Staging {
        folder,
        names: Vec::new(),
    };
    let mut block = vec![0; 256 * 1024];
    let mut staged_files = Vec::with_capacity(items.len());
    for item in &mut items {
        let name = random();
        let mut file = tokio::fs::File::create_new(stage.folder.join(&name)).await?;
        stage.names.push(name);
        let mut left = item.size as usize;
        let mut hash = Sha256::new();
        while left > 0 {
            let n = left.min(block.len());
            stream
                .read_exact(&mut block[..n])
                .await
                .map_err(|_| Client("上传数据不完整"))?;
            hash.update(&block[..n]);
            let _disk = app.storage.write().await;
            file.write_all(&block[..n]).await?;
            left -= n;
        }
        let digest = format!("{:x}", hash.finalize());
        ensure!(
            item.sha256.is_empty() || item.sha256 == digest,
            Client("内容校验失败，请重新上传")
        );
        item.sha256 = digest;
        file.flush().await?;
        staged_files.push(file);
    }
    ensure!(
        stream.read(&mut block[..1]).await? == 0,
        Client("上传长度不一致")
    );
    // The filesystem can coalesce commits. Every original must still be
    // durable before we take the database write lock or journal a rename.
    let disk = app.storage.write().await;
    stream::iter(staged_files)
        .map(|file| async move { file.sync_all().await })
        .buffer_unordered(4)
        .try_collect::<Vec<_>>()
        .await?;
    Ok((owner, pool, items, stage, disk))
}

fn commit(
    app: &App,
    h: &HeaderMap,
    u: i64,
    pool: String,
    items: Vec<Entry>,
    mut stage: Staging,
) -> Result<Response> {
    let mut c = app.db()?;
    let clock = Instant::now();
    let tx = c.transaction_with_behavior(Immediate)?;
    ensure!(auth(&tx, h)?.id == u, Client("请重新登录"));
    ensure!(app.current(&tx)? == pool, Client("存储设置已变更，请重试"));
    let mut moves = native::Moves::default();
    let mut receipts = Vec::new();
    let mut fresh = std::collections::HashMap::<String, String>::new();
    let mut previous = String::new();
    for (index, (entry, name)) in items.iter().zip(&stage.names).enumerate() {
        let v = serde_json::to_value(entry)?;
        let source = if let Some(parts) = &entry.folders {
            digest(&json!([parts, entry.name, entry.sha256]).to_string())
        } else {
            format!("web:{}", entry.key)
        };
        let mut done = true;
        let id = if let Some(id) = fresh.get(&source) {
            id.clone()
        } else {
            let known: Option<(String, i64)> = tx
                .query_row(
                    "SELECT id,ready FROM files WHERE uid=? AND source=? AND trash=0
                     AND ready<>2 ORDER BY ready DESC LIMIT 1",
                    params![u, source],
                    |r| Ok((r.get(0)?, r.get(1)?)),
                )
                .optional()?;
            // Never replace, append to or cancel an existing legacy upload.
            if matches!(known, Some((_, 0))) {
                return Ok((
                    StatusCode::CONFLICT,
                    Json(json!({"resume":true,"index":index,"error":"请继续分块上传"})),
                )
                    .into_response());
            }
            if let Some((id, _)) = known {
                let path = app.blob(&tx, &id)?;
                ensure!(
                    fs::metadata(&path)?.len() == entry.size
                        && library::checksum(fs::File::open(path)?)? == entry.sha256,
                    Client("云端原件已改变，请重新扫描")
                );
                id
            } else {
                let info = library::begin(app, &tx, u, &v)?;
                let id = strval(&info, "id").to_owned();
                done = info["done"] == true;
                if !done {
                    let changed = tx.execute(
                        "UPDATE files SET ready=1,hash=?,source=?,created=?
                         WHERE id=? AND uid=? AND ready=0",
                        params![entry.sha256, source, now(), id, u],
                    )?;
                    ensure!(changed == 1, Client("上传已取消"));
                    moves.plan(app, &tx, &id, FsPath::new(DIR).join(name))?;
                    if media::format(&entry.name).0 == "image" {
                        tx.execute("INSERT INTO batch_index(file) VALUES(?)", [&id])?;
                    }
                }
                id
            }
        };
        if entry.paired {
            // An earlier upload may have been moved. Never relink across
            // directories or replace a different pairing on retry.
            tx.execute(
                "INSERT OR IGNORE INTO live_pairs(photo,movie)
                 SELECT p.id,m.id FROM files p JOIN files m ON m.parent=p.parent
                 WHERE p.id=? AND m.id=? AND p.uid=? AND m.uid=p.uid AND p.ready=1
                 AND m.ready=1 AND p.trash=0 AND m.trash=0 AND p.kind='image' AND m.kind='video'",
                params![previous, id, u],
            )?;
            ensure!(
                tx.has(
                    "SELECT 1 FROM live_pairs WHERE photo=? AND movie=?",
                    params![previous, id]
                )?,
                Client("备份参数错误")
            );
        }
        previous.clone_from(&id);
        fresh.insert(source, id.clone());
        receipts.push(json!({"id":id,"sha256":entry.sha256,"existing":done}));
    }
    studio::event(&tx, u, "batch");
    if let Err(err) = moves.commit_batch(app, tx) {
        // If rollback itself failed, journal recovery must still have its sources.
        if fs::read_dir(app.root.join("journal")).map_or(true, |mut d| d.next().is_some()) {
            stage.names.clear();
        }
        return Err(err);
    }
    for r in &receipts { app.covers.enqueue(strval(r,"id")); }
    wake();
    Ok(Json(json!({"items":receipts,"commitMs":clock.elapsed().as_millis()})).into_response())
}

pub fn index_page(c: &Connection, u: i64, v: &Value) -> Result<Value> {
    let cursor = v["cursor"].as_i64().unwrap_or(0);
    let mut stmt = c.prepare(
        "SELECT rowid,id,size,hash FROM files WHERE uid=? AND rowid>?
         AND ready=1 AND trash=0 AND kind NOT IN ('folder','sealed') ORDER BY rowid LIMIT 513",
    )?;
    let mut rows = stmt.query(params![u, cursor])?;
    let mut out = Vec::new();
    let mut last = cursor;
    let mut more = false;
    while let Some(row) = rows.next()? {
        if out.len() == 512 {
            more = true;
            break;
        }
        last = row.get(0)?;
        out.push(json!({"id":row.get::<_,String>(1)?,"size":row.get::<_,i64>(2)?,"hash":row.get::<_,String>(3)?}));
    }
    Ok(json!({"items":out,"cursor":last,"more":more}))
}

// Work survives a crash. Read metadata without a write lock and condition
// the short update on unchanged content to avoid racing edits or rescans.
fn index_some(app: &App, after: i64) -> Result<Option<i64>> {
    let mut c = app.db()?;
    let jobs = c
        .prepare(
            "SELECT b.file,f.hash,b.rowid FROM batch_index b JOIN files f ON f.id=b.file
         WHERE b.rowid>? AND f.ready=1 AND f.trash=0 ORDER BY b.rowid LIMIT 16",
        )?
        .query_map([after], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, i64>(2)?,
            ))
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    let Some(&(_, _, last)) = jobs.last() else {
        return Ok(None);
    };
    let mut output = Vec::new();
    for (id, hash, _) in jobs {
        // A missing offline original must not stall the whole queue.
        if let Ok(path) = app.blob(&c, &id)
            && path.is_file()
        {
            output.push((id, hash, studio::meta(&path)));
        }
    }
    if output.is_empty() {
        return Ok(Some(last));
    }
    let tx = c.transaction_with_behavior(Immediate)?;
    for (id, hash, m) in output {
        if tx.has(
            "SELECT 1 FROM files WHERE id=? AND hash=? AND trash=0 AND ready=1",
            params![id, hash],
        )? {
            studio::save_meta(&tx, &id, &m)?;
        }
        tx.execute("DELETE FROM batch_index WHERE file=?", [id])?;
    }
    tx.commit()?;
    Ok(Some(last))
}
pub fn wake() {
    WAKE.notify_one();
}
pub fn worker(app: App) {
    tokio::spawn(async move {
        let mut cursor = 0;
        loop {
            let state = app.clone();
            let disk = app.storage.index_turn().await;
            match tokio::task::spawn_blocking(move || {
                let _slot = disk;
                index_some(&state, cursor)
            })
            .await
            {
                Ok(Ok(Some(last))) => {
                    cursor = last;
                    continue;
                }
                Ok(Err(e)) => eprintln!("batch index: {e}"),
                Err(e) => eprintln!("batch worker: {e}"),
                _ => {}
            }
            cursor = 0;
            let _ = tokio::time::timeout(Duration::from_secs(60), WAKE.notified()).await;
        }
    });
}
