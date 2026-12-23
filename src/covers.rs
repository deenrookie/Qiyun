//! Disposable grid cache. No attachments to index.db, no writes to the original tree.
use super::*;
use axum::extract::Request;
use std::{
    sync::{Mutex, OnceLock},
    time::Duration,
};
use tokio::sync::{Mutex as AsyncMutex, mpsc};

const MAX_JPEG: usize = 96 * 1024;
const MAX_FRAME: usize = 2 * 1024 * 1024;
#[derive(Default)]
pub struct Cache {
    db: Mutex<Option<Connection>>,
    stripes: [AsyncMutex<()>; 32],
    jobs: OnceLock<mpsc::Sender<String>>,
    overflow: std::sync::atomic::AtomicBool,
}
#[derive(Clone)]
struct Asset {
    id: String,
    hash: String,
    name: String,
}
impl Asset {
    fn lookup(c: &Connection, id: &str) -> Result<Self> {
        native::key(id)?;
        let (hash, name): (String, String) = c.query_row(
            "SELECT hash,name FROM files WHERE id=? AND ready=1 AND trash=0
             AND kind IN ('image','video')",
            [id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )?;
        native::key(&hash)?;
        Ok(Self {
            id: id.into(),
            hash,
            name,
        })
    }
    fn special(&self) -> Option<&'static str> {
        if media::format(&self.name).0 == "video" {
            Some("poster")
        } else if derivative::special(&self.name) {
            Some("small")
        } else {
            None
        }
    }
}
impl Cache {
    fn with<T>(&self, app: &App, f: impl FnOnce(&mut Connection) -> Result<T>) -> Result<T> {
        let mut guard = self.db.lock().unwrap();
        if guard.is_none() {
            let dir = app.root.join("thumb");
            for name in ["grid.db", "grid.db-wal", "grid.db-shm", "grid.db-journal"] {
                native::plain(&dir.join(name))?;
            }
            let db = Connection::open(dir.join("grid.db"))?;
            db.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL;
              PRAGMA cache_size=-1024; PRAGMA wal_autocheckpoint=512;
              CREATE TABLE IF NOT EXISTS grid(id TEXT PRIMARY KEY, hash TEXT NOT NULL,jpeg BLOB NOT NULL);
              CREATE TABLE IF NOT EXISTS previews(id TEXT PRIMARY KEY, hash TEXT NOT NULL,jpeg BLOB NOT NULL);")?;
            *guard = Some(db);
        }
        f(guard.as_mut().unwrap())
    }
    pub fn forget(&self, app: &App, id: &str) {
        if app.root.join("thumb/grid.db").exists() {
            let _ = self.with(app, |c| {
                c.execute("DELETE FROM grid WHERE id=?", [id])?;
                c.execute("DELETE FROM previews WHERE id=?", [id])?;
                Ok(())
            });
        }
    }
    pub fn enqueue(&self, id: &str) {
        if let Some(q) = self.jobs.get()
            && q.try_send(id.to_owned()).is_err()
        {
            self.overflow
                .store(true, std::sync::atomic::Ordering::Relaxed);
        }
    }
}
fn hit(app: &App, a: &Asset, large: bool) -> Option<Vec<u8>> {
    let sql = if large {
        "SELECT jpeg FROM previews WHERE id=? AND hash=?"
    } else {
        "SELECT jpeg FROM grid WHERE id=? AND hash=?"
    };
    let buf = app
        .covers
        .with(app, |c| {
            Ok(
                c.query_row(sql, params![a.id, a.hash], |r| r.get::<_, Vec<u8>>(0))
                    .optional()?,
            )
        })
        .ok()
        .flatten();
    if let Some(b) = buf
        && b.starts_with(&[255, 216])
        && b.ends_with(&[255, 217])
    {
        return Some(b);
    }
    if large {
        return None;
    }
    // Preserve previously generated thumbnails on upgrades.
    let name = match a.special() {
        Some(mode) => format!("{}.{}.{mode}", a.id, &a.hash[..32]),
        None => a.id.clone(),
    };
    let path = app.root.join("thumb").join(name);
    let m = native::plain(&path).ok()??;
    if !m.is_file() || m.len() > 1024 * 1024 {
        return None;
    }
    let b = fs::read(path).ok()?;
    (b.starts_with(&[255, 216]) && b.ends_with(&[255, 217])).then_some(b)
}
fn store(app: &App, rows: &[(&str, &str, &[u8])], large: bool) -> Result<()> {
    if rows.is_empty() {
        return Ok(());
    }
    ensure!(
        fs2::available_space(&app.root)? > 128 << 20,
        "low disk space"
    );
    app.covers.with(app, |c| {
        let tx = c.transaction()?;
        let sql = if large {
            "INSERT OR REPLACE INTO previews VALUES(?,?,?)"
        } else {
            "INSERT INTO grid VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET
             hash=excluded.hash,jpeg=excluded.jpeg WHERE grid.hash<>excluded.hash"
        };
        for (id, hash, jpeg) in rows {
            tx.execute(sql, params![id, hash, jpeg])?;
        }
        if large {
            // Rolling window of at most 1024 one-MiB previews, independent of originals.
            tx.execute(
                "DELETE FROM previews WHERE rowid <=
                (SELECT rowid FROM previews ORDER BY rowid DESC LIMIT 1 OFFSET 1024)",
                [],
            )?;
        }
        tx.commit()?;
        Ok(())
    })
}
fn generate(app: &App, a: &Asset, large: bool) -> Result<Vec<u8>> {
    if let Some(bytes) = hit(app, a, large) {
        return Ok(bytes);
    }
    let source = app.blob(&*app.db()?, &a.id)?;
    let data = if let Some(mode) = a.special() {
        ensure!(!router_mode() && !large, "unsupported");
        let tmp = app.root.join("thumb").join(format!("{}.part", random()));
        let result = derivative::convert(mode, &source, &tmp).and_then(|_| Ok(fs::read(&tmp)?));
        let _ = fs::remove_file(tmp);
        result?
    } else {
        let side = if large {
            1440
        } else if router_mode() {
            256
        } else {
            420
        };
        let img = media::thumbnail(&source, side)?;
        // Generate both sizes from one read during backfill. Large images
        // that cannot be previewed may still have a client-supplied grid.
        if large
            && hit(app, a, false).is_none()
            && Asset::lookup(&*app.db()?, &a.id)?.hash == a.hash
        {
            let mut grid = Vec::new();
            image::codecs::jpeg::JpegEncoder::new_with_quality(&mut grid, 80)
                .encode_image(&img.thumbnail(420, 420).to_rgb8())?;
            let _ = store(app, &[(&a.id, &a.hash, &grid)], false);
        }
        let mut data = Vec::new();
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut data, if large { 84 } else { 80 })
            .encode_image(&img.to_rgb8())?;
        data
    };
    ensure!(Asset::lookup(&*app.db()?, &a.id)?.hash == a.hash, "changed");
    if data.len() <= 1 << 20 {
        let _ = store(app, &[(&a.id, &a.hash, &data)], large);
    }
    Ok(data)
}
async fn build(app: App, a: Asset, large: bool, background: bool) -> Result<Vec<u8>> {
    let stripe = (u8::from_str_radix(&a.id[..2], 16)? % 32) as usize;
    let cache = app.covers.clone();
    let lock = cache.stripes[stripe].lock().await;
    let permit = if background {
        app.images.clone().try_acquire_owned()?
    } else {
        app.images.clone().acquire_owned().await?
    };
    let result = tokio::task::spawn_blocking(move || {
        let _guard = permit;
        generate(&app, &a, large)
    })
    .await?;
    drop(lock);
    result
}
pub async fn preview(State(app): State<App>, Path(id): Path<String>, req: Request) -> Response {
    respond(app, id, req, false, true).await
}
pub async fn respond(app: App, id: String, req: Request, guest: bool, large: bool) -> Response {
    let state = app.clone();
    let headers = req.headers().clone();
    let lookup = tokio::task::spawn_blocking(move || -> Result<_> {
        let c = state.db()?;
        if !guest {
            media::authorized(&c, &id, auth(&c, &headers)?.id)?;
        }
        let asset = Asset::lookup(&c, &id)?;
        drop(c);
        let cached = hit(&state, &asset, large);
        Ok((asset, cached))
    })
    .await;
    let (a, cache) = match lookup {
        Ok(Ok(x)) => x,
        Ok(Err(e)) => return error(e),
        Err(e) => return error(e.into()),
    };
    let data = if let Some(bytes) = cache {
        bytes
    } else {
        if (large && (router_mode() || a.special().is_some()))
            || (router_mode() && a.special().is_some())
        {
            return StatusCode::UNSUPPORTED_MEDIA_TYPE.into_response();
        }
        match build(app, a, large, false).await {
            Ok(data) => data,
            Err(_) => return StatusCode::UNSUPPORTED_MEDIA_TYPE.into_response(),
        }
    };
    ([("content-type", "image/jpeg")], data).into_response()
}

// Re-encode only bounded JPEGs. Never persist EXIF, embedded GPS or trailing bytes.
fn sanitize(data: &[u8]) -> Result<Vec<u8>> {
    let mut reader =
        image::ImageReader::with_format(std::io::Cursor::new(data), image::ImageFormat::Jpeg);
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(512);
    limits.max_image_height = Some(512);
    limits.max_alloc = Some(4 << 20);
    reader.limits(limits);
    let img = reader.decode()?.to_rgb8();
    let mut out = vec![];
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 85).encode_image(&img)?;
    ensure!(out.len() <= MAX_JPEG, "size");
    Ok(out)
}
fn accept(app: &App, h: &HeaderMap, mut frame: &[u8]) -> Result<Value> {
    let c = app.db()?;
    let user = auth(&c, h)?.id;
    let bad = || Client("备份参数错误");
    let mut rows = Vec::new();
    let mut count = 0;
    while !frame.is_empty() {
        count += 1;
        ensure!(count <= 32 && frame.len() >= 132, bad());
        let id = std::str::from_utf8(&frame[..64]).map_err(|_| bad())?;
        let hash = std::str::from_utf8(&frame[64..128]).map_err(|_| bad())?;
        let length = u32::from_be_bytes(frame[128..132].try_into()?) as usize;
        ensure!(
            length > 0 && length <= MAX_JPEG && frame.len() >= 132 + length,
            bad()
        );
        native::key(id)?;
        native::key(hash)?;
        let (data, rest) = frame[132..].split_at(length);
        frame = rest;
        ensure!(
            c.has(
                "SELECT 1 FROM files WHERE id=? AND uid=? AND hash=? AND ready=1
             AND trash=0 AND kind IN ('image','video')",
                params![id, user, hash],
            )?,
            bad()
        );
        let a = Asset::lookup(&c, id)?;
        if hit(app, &a, false).is_none() {
            rows.push((id, hash, sanitize(data).map_err(|_| bad())?));
        }
    }
    ensure!(count > 0, bad());
    let refs: Vec<_> = rows
        .iter()
        .map(|(id, hash, data)| (*id, *hash, data.as_slice()))
        .collect();
    store(app, &refs, false)?;
    Ok(json!({"accepted":count}))
}
static INGEST: Semaphore = Semaphore::const_new(1);
pub async fn upload(
    State(app): State<App>,
    headers: HeaderMap,
    body: axum::body::Body,
) -> Response {
    if !headers.contains_key("x-qiyun") {
        return StatusCode::FORBIDDEN.into_response();
    }
    let Ok(Ok(permit)) = tokio::time::timeout(Duration::from_secs(2), INGEST.acquire()).await
    else {
        return StatusCode::TOO_MANY_REQUESTS.into_response();
    };
    let Ok(Ok(bytes)) = tokio::time::timeout(
        Duration::from_secs(12),
        axum::body::to_bytes(body, MAX_FRAME),
    )
    .await
    else {
        return StatusCode::PAYLOAD_TOO_LARGE.into_response();
    };
    tokio::task::spawn_blocking(move || {
        let _guard = permit;
        accept(&app, &headers, &bytes)
            .map(Json)
            .map(IntoResponse::into_response)
            .unwrap_or_else(error)
    })
    .await
    .unwrap_or_else(|e| error(e.into()))
}

// Bounded queue for new uploads. Restart walks existing rows newest first,
// using a keyset cursor and never holding a DB lease while decoding.
pub fn worker(app: App) {
    if router_mode() {
        return;
    }
    let (tx, mut rx) = mpsc::channel::<String>(512);
    app.covers.jobs.set(tx).unwrap();
    tokio::spawn(async move {
        let mut cursor = i64::MAX;
        let mut preview_budget = 512usize;
        let mut history = Vec::new();
        let mut jobs = tokio::task::JoinSet::new();
        let p = adaptive::policy();
        loop {
            while jobs.try_join_next().is_some() {}
            let quiet = app.storage.quiet_for(Duration::from_secs(2));
            let budget = if quiet {
                p.slots.saturating_sub(1).max(1)
            } else if p.fast() {
                1
            } else {
                0
            };
            if jobs.len() >= budget {
                if budget == 0 {
                    tokio::time::sleep(Duration::from_millis(250)).await;
                } else {
                    jobs.join_next().await;
                }
                continue;
            }
            let (id, allow_preview) = if let Ok(id) = rx.try_recv() {
                (id, true)
            } else if let Some(id) = history.pop() {
                let recent = preview_budget > 0;
                preview_budget = preview_budget.saturating_sub(1);
                (id, recent)
            } else if app
                .covers
                .overflow
                .swap(false, std::sync::atomic::Ordering::Relaxed)
            {
                cursor = i64::MAX;
                preview_budget = 512;
                continue;
            } else if cursor > 0 {
                let state = app.clone();
                let page = tokio::task::spawn_blocking(move || -> Result<Vec<(i64, String)>> {
                    let c = state.db()?;
                    let mut stmt = c.prepare(
                        "SELECT rowid,id FROM files WHERE rowid<? AND ready=1 AND trash=0
                         AND kind IN ('image','video') ORDER BY rowid DESC LIMIT 64",
                    )?;
                    let rows = stmt.query_map([cursor], |r| Ok((r.get(0)?, r.get(1)?)))?;
                    Ok(rows.collect::<rusqlite::Result<_>>()?)
                })
                .await;
                if let Ok(Ok(rows)) = page {
                    cursor = rows.last().map_or(0, |r| r.0);
                    history.extend(rows.into_iter().rev().map(|r| r.1));
                }
                tokio::time::sleep(Duration::from_millis(150)).await;
                continue;
            } else {
                let Some(id) = rx.recv().await else { return };
                history.push(id);
                continue;
            };
            let state = app.clone();
            jobs.spawn(async move {
                let reader = state.clone();
                let Ok(Ok(a)) =
                    tokio::task::spawn_blocking(move || Asset::lookup(&*reader.db()?, &id)).await
                else {
                    return;
                };
                let preview = allow_preview
                    && a.special().is_none()
                    && state.storage.quiet_for(Duration::from_secs(2));
                if preview {
                    let _ = build(state.clone(), a.clone(), true, true).await;
                }
                let _ = build(state, a, false, true).await;
            });
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn cache_bypasses_all_decoders_but_never_authorization() -> Result<()> {
        let dir = std::env::temp_dir().join(format!("qy-grid-{}", random()));
        fs::create_dir(&dir)?;
        {
            let (app, _locks) = native::open(&dir)?;
            let c = app.db()?;
            c.execute_batch(include_str!("schema.sql"))?;
            c.execute("INSERT INTO users VALUES(1,'demo','',0)", [])?;
            c.execute(
                "INSERT INTO sessions(uid,digest,until) VALUES(1,?,?)",
                params![digest("test"), now() + 60],
            )?;
            let id = random();
            let hash = random();
            c.execute(
                "INSERT INTO files(id,uid,name,kind,hash) VALUES(?,1,'demo.mov','video',?)",
                params![id, hash],
            )?;
            store(&app, &[(&id, &hash, &[255, 216, 255, 217])], false)?;
            let _block = app
                .images
                .acquire_many(app.images.available_permits() as u32)
                .await?;
            for (auth, status) in [("test", 200), ("expired", 401)] {
                let req = Request::builder()
                    .header("authorization", format!("Bearer {auth}"))
                    .body(axum::body::Body::empty())?;
                let response = tokio::time::timeout(
                    Duration::from_secs(2),
                    media::thumb(State(app.clone()), Path(id.clone()), req),
                )
                .await?;
                assert_eq!(response.status(), status);
            }
        }
        fs::remove_dir_all(dir)?;
        Ok(())
    }
}
