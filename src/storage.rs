//! Process-local limits. All durable state lives in SQLite and the original files.
use super::*;
use std::{
    ops::{Deref, DerefMut},
    sync::{Mutex, MutexGuard},
    time::{Duration, Instant},
};
use tokio::sync::OwnedSemaphorePermit;

pub struct Storage {
    idle: Mutex<Vec<Connection>>,
    pub requests: Arc<Semaphore>,
    disk: Arc<Semaphore>,
    last_write: Mutex<Option<Instant>>,
    // Fixed stripes avoid retaining one lock or hash per abandoned phone job.
    // A collision only costs a disk verification, never a partial hash match.
    streams: [Mutex<Option<Rolling>>; 64],
    retired: Mutex<Vec<String>>,
}

impl Storage {
    pub fn new() -> Self {
        Self {
            idle: Mutex::default(),
            last_write: Mutex::default(),
            requests: Arc::new(Semaphore::new(if router_mode() { 4 } else { 12 })),
            disk: Arc::new(Semaphore::new(if router_mode() { 1 } else { 3 })),
            streams: std::array::from_fn(|_| Mutex::default()),
            retired: Mutex::default(),
        }
    }

    // Acquire only after reading the body. Never occupy an IO slot waiting on a phone.
    pub async fn write(&self) -> OwnedSemaphorePermit {
        *self.last_write.lock().unwrap() = Some(Instant::now());
        self.disk
            .clone()
            .acquire_owned()
            .await
            .expect("storage is never closed")
    }

    pub fn quiet_for(&self, duration: Duration) -> bool {
        self.last_write
            .lock()
            .unwrap()
            .is_none_or(|at| at.elapsed() >= duration)
    }

    // Small bursts when idle. Under sustained writes, join the FIFO after a
    // bounded delay rather than competing on every incoming batch or starving.
    pub async fn index_turn(&self) -> OwnedSemaphorePermit {
        let start = Instant::now();
        loop {
            tokio::time::sleep(Duration::from_millis(60)).await;
            if start.elapsed() >= Duration::from_millis(if router_mode() { 480 } else { 120 }) {
                return self
                    .disk
                    .clone()
                    .acquire_owned()
                    .await
                    .expect("storage is never closed");
            }
            if self.quiet_for(Duration::from_millis(180))
                && let Ok(slot) = self.disk.clone().try_acquire_owned()
            {
                return slot;
            }
        }
    }
    pub fn try_idle(&self) -> Option<OwnedSemaphorePermit> {
        self.disk.clone().try_acquire_owned().ok()
    }

    pub fn stream(&self, id: &str) -> Result<MutexGuard<'_, Option<Rolling>>> {
        native::key(id)?;
        let stripe = u8::from_str_radix(&id[..2], 16)? as usize % self.streams.len();
        self.streams[stripe]
            .lock()
            .map_err(|_| anyhow::anyhow!("upload lock poisoned"))
    }

    // A marker can be retired only AFTER its journal removal is durable.
    // Reap on a subsequent transaction, saving a separate WAL commit. If that
    // transaction rolls back or the server stops, native::recover clears leftovers.
    pub fn retire(&self, id: String) {
        self.retired.lock().unwrap().push(id);
    }

    pub fn reap(&self, tx: &Connection) -> Result<()> {
        let ids = std::mem::take(&mut *self.retired.lock().unwrap());
        if !ids.is_empty() {
            let mut delete = tx.prepare("DELETE FROM fs_commits WHERE id=?")?;
            for id in ids {
                delete.execute([id])?;
            }
        }
        Ok(())
    }
}

// Keep SQLite's normal automatic checkpoint as a hard-workload fallback.
// Opportunistically copy outstanding WAL pages back without waiting for readers.
pub fn checkpoints(app: App) {
    tokio::spawn(async move {
        let mut completed = None;
        loop {
            tokio::time::sleep(Duration::from_secs(5)).await;
            if !app.storage.quiet_for(Duration::from_secs(2)) {
                continue;
            }
            let Some(slot) = app.storage.try_idle() else {
                continue;
            };
            let state = app.clone();
            let run = tokio::task::spawn_blocking(move || -> Result<_> {
                let _slot = slot;
                let path = state.root.join("index.db-wal");
                let Ok(meta) = fs::metadata(path) else {
                    return Ok(completed);
                };
                let modified = meta.modified()?;
                if meta.len() < 1024 * 1024 || completed == Some(modified) {
                    return Ok(completed);
                }
                let c = state.db()?;
                let (busy, pages, copied): (i64, i64, i64) =
                    c.query_row("PRAGMA wal_checkpoint(PASSIVE)", [], |r| {
                        Ok((r.get(0)?, r.get(1)?, r.get(2)?))
                    })?;
                Ok((busy == 0 && pages == copied).then_some(modified))
            })
            .await;
            match run {
                Ok(Ok(stamp)) => completed = stamp,
                Ok(Err(e)) => eprintln!("checkpoint: {e}"),
                Err(e) => eprintln!("checkpoint worker: {e}"),
            }
        }
    });
}

// Bound idle memory, never wait for a lease (some operations nest). API,
// thumbnail and transfer permits limit active work independently.
pub struct Lease {
    storage: Arc<Storage>,
    conn: Option<Connection>,
}
impl Deref for Lease {
    type Target = Connection;
    fn deref(&self) -> &Connection {
        self.conn.as_ref().unwrap()
    }
}
impl DerefMut for Lease {
    fn deref_mut(&mut self) -> &mut Connection {
        self.conn.as_mut().unwrap()
    }
}
impl Drop for Lease {
    fn drop(&mut self) {
        let c = self.conn.take().unwrap();
        if std::thread::panicking() || !c.is_autocommit() {
            return;
        }
        // Semantic and story searches use request-local temporary rankings.
        if !router_mode() && c.execute_batch("DROP TABLE IF EXISTS temp.ranked").is_err() {
            return;
        }
        let mut idle = self.storage.idle.lock().unwrap();
        if idle.len() < if router_mode() { 3 } else { 6 } {
            idle.push(c);
        }
    }
}
impl App {
    pub fn db(&self) -> Result<Lease> {
        let cached = self.storage.idle.lock().unwrap().pop();
        let conn = match cached {
            Some(c) => c,
            None => {
                let c = Connection::open(self.root.join("index.db"))?;
                c.busy_timeout(Duration::from_secs(15))?;
                c.execute_batch("PRAGMA foreign_keys=ON; PRAGMA synchronous=FULL;")?;
                if router_mode() {
                    c.execute_batch(
                        "PRAGMA cache_size=-512; PRAGMA mmap_size=0; PRAGMA temp_store=FILE;",
                    )?;
                }
                c
            }
        };
        Ok(Lease {
            storage: self.storage.clone(),
            conn: Some(conn),
        })
    }
}

#[derive(PartialEq, Eq, Debug)]
pub struct Stamp {
    pub len: u64,
    modified: SystemTime,
    #[cfg(unix)]
    identity: (u64, u64, i64, i64),
    #[cfg(windows)]
    created: u64,
}
impl Stamp {
    pub fn read(meta: fs::Metadata) -> Result<Self> {
        #[cfg(unix)]
        use std::os::unix::fs::MetadataExt;
        #[cfg(windows)]
        use std::os::windows::fs::MetadataExt;
        Ok(Self {
            len: meta.len(),
            modified: meta.modified()?,
            #[cfg(unix)]
            identity: (meta.dev(), meta.ino(), meta.ctime(), meta.ctime_nsec()),
            #[cfg(windows)]
            created: meta.creation_time(),
        })
    }
}

pub struct Rolling {
    id: String,
    stamp: Stamp,
    hash: Sha256,
}
impl Rolling {
    pub fn append(
        slot: &mut Option<Self>,
        id: &str,
        file: fs::File,
        path: &std::path::Path,
        bytes: &[u8],
        expected_offset: u64,
        has_checksum: bool,
    ) -> Result<u64> {
        use std::io::Write;
        let mut file = file;
        let before = Stamp::read(file.metadata()?)?;
        ensure!(before.len == expected_offset, Client("分块位置或长度错误"));
        let state = if has_checksum && before.len == 0 {
            Some(Sha256::new())
        } else {
            slot.take()
                .filter(|s| s.id == id && s.stamp == before)
                .map(|s| s.hash)
        };
        file.write_all(bytes)?;
        drop(file); // Windows finalizes write timestamps when the writer closes.
        let stamp = Stamp::read(fs::metadata(path)?)?;
        ensure!(
            stamp.len == expected_offset + bytes.len() as u64,
            Client("分块位置或长度错误")
        );
        let offset = stamp.len;
        if let Some(mut hash) = state {
            hash.update(bytes);
            *slot = Some(Self {
                id: id.to_owned(),
                stamp,
                hash,
            });
        }
        Ok(offset)
    }

    pub fn complete(self, id: &str, stamp: &Stamp) -> Option<String> {
        (self.id == id && self.stamp == *stamp).then(|| format!("{:x}", self.hash.finalize()))
    }
}
