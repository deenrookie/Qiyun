//! Reconcile only registered account trees. The disk is read-only during reconciliation.
use super::*;
use anyhow::Context;
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    path::Path as FsPath,
};

struct Entry {
    pool: String,
    size: u64,
    time: i64,
    hash: String,
}
impl Entry {
    fn folder(&self) -> bool {
        self.hash.is_empty()
    }
}
type Tree = BTreeMap<PathBuf, Entry>;

fn walk(tree: &mut Tree, pool: &str, base: &FsPath, rel: &FsPath, depth: usize) -> Result<()> {
    let dir = native::checked(base, rel, false)?;
    ensure!(
        dir.is_dir(),
        Client("账号目录缺失，请检查挂载与目录名，未改动索引")
    );
    for child in fs::read_dir(&dir)? {
        let child = child?;
        let name = child
            .file_name()
            .into_string()
            .map_err(|_| Client("文件名需要 UTF-8"))?;
        ensure!(depth < 256, Client("目录过深"));
        native::valid(&name).with_context(|| {
            if crate::english_console() {
                format!("Incompatible name {name:?}")
            } else {
                format!("名称不兼容 {name:?}")
            }
        })?;
        let path = rel.join(&name);
        let disk = child.path();
        let m = native::plain(&disk)?.context("扫描时目录发生变化")?;
        let time = m
            .modified()?
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs() as i64;
        if m.is_dir() {
            if let Some(prev) = tree.get(&path) {
                ensure!(prev.folder(), Client("多个存储池存在同名冲突"));
            } else {
                tree.insert(
                    path.clone(),
                    Entry {
                        pool: pool.into(),
                        size: 0,
                        time,
                        hash: String::new(),
                    },
                );
            }
            walk(tree, pool, base, &path, depth + 1)?;
        } else {
            ensure!(!tree.contains_key(&path), Client("多个存储池存在同名冲突"));
            let hash = library::checksum(fs::File::open(&disk)?)?;
            let after = native::plain(&disk)?.context("扫描时文件被移除")?;
            ensure!(
                m.len() == after.len() && m.modified()? == after.modified()?,
                Client("文件正在写入，请稍后重试")
            );
            tree.insert(
                path,
                Entry {
                    pool: pool.into(),
                    size: m.len(),
                    time,
                    hash,
                },
            );
        }
    }
    Ok(())
}
#[derive(Default, serde::Serialize)]
struct Counts {
    files: usize,
    folders: usize,
    added: usize,
    updated: usize,
    moved: usize,
    missing: usize,
    unchanged: usize,
    restored: usize,
}
struct Old {
    id: String,
    path: PathBuf,
    hash: String,
    missing: bool,
}
pub fn run(app: &App, c: &mut Connection) -> Result<Value> {
    let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    ensure!(
        !tx.has("SELECT 1 FROM files WHERE ready=0", [])?,
        Client("请先完成或取消未完成的上传")
    );
    let mut counts = Counts::default();
    for user in studio::items(&tx, "SELECT id,name FROM users", [])? {
        let uid = user["id"].as_i64().context("账号异常")?;
        let name = strval(&user, "name");
        native::valid(name)?;
        let mut tree = Tree::new();
        for (pool, base) in app.pools.iter() {
            walk(&mut tree, pool, base, FsPath::new(name), 0)?;
        }
        reconcile(app, &tx, uid, name, tree, &mut counts)?;
    }
    tx.commit()?;
    Ok(serde_json::to_value(counts)?)
}

fn reconcile(
    app: &App,
    c: &Connection,
    uid: i64,
    name: &str,
    tree: Tree,
    n: &mut Counts,
) -> Result<()> {
    let mut before = Vec::new();
    let mut by_path = HashMap::new();
    let mut by_hash: HashMap<String, Vec<usize>> = HashMap::new();
    let mut frequency = HashMap::new();
    for e in tree.values() {
        *frequency.entry(e.hash.clone()).or_insert(0) += 1;
    }
    for row in studio::items(
        c,
        "SELECT id,hash,ready,path FROM files LEFT JOIN missing ON missing.file=files.id WHERE uid=? AND trash=0 AND kind<>'sealed' ORDER BY ready DESC,files.rowid",
        [uid],
    )? {
        let id = strval(&row, "id").to_owned();
        let missing = row["ready"] == 2;
        let path = if missing {
            PathBuf::from(row["path"].as_str().context("缺失路径记录")?)
        } else {
            native::relative(c, &id)?
        };
        let hash = strval(&row, "hash").to_owned();
        let i = before.len();
        by_path.insert((path.clone(), hash.is_empty()), i);
        if !hash.is_empty() {
            by_hash.entry(hash.clone()).or_default().push(i);
        }
        before.push(Old {
            id,
            path,
            hash,
            missing,
        });
    }
    // Vacate names inside this transaction, including swaps and moves into new folders.
    c.execute(
        "UPDATE files SET ready=2 WHERE uid=? AND ready=1 AND trash=0 AND kind<>'sealed'",
        [uid],
    )?;
    let mut parents = HashMap::from([(PathBuf::from(name), String::new())]);
    let mut matched = HashSet::new();
    for (path, e) in &tree {
        let parent = parents
            .get(path.parent().context("父目录无效")?)
            .context("找不到父目录")?;
        let leaf = path
            .file_name()
            .and_then(|s| s.to_str())
            .context("文件名无效")?;
        let dir = e.folder();
        let kind = if dir {
            n.folders += 1;
            "folder"
        } else {
            n.files += 1;
            media::format(leaf).0
        };
        let hit = by_path.get(&(path.clone(), dir)).copied().or_else(|| {
            let hits = by_hash.get(&e.hash)?;
            if hits.len() == 1
                && frequency[&e.hash] == 1
                && !tree.contains_key(&before[hits[0]].path)
            {
                Some(hits[0])
            } else {
                None
            }
        });
        let mut refresh = true;
        let id = if let Some(i) = hit {
            ensure!(matched.insert(i), "索引重复匹配");
            let old = &before[i];
            let changed = old.hash != e.hash;
            refresh = changed || old.path != *path;
            if old.missing {
                n.restored += 1;
            } else if changed {
                n.updated += 1;
            } else if old.path != *path {
                n.moved += 1;
            } else {
                n.unchanged += 1;
            }
            c.execute(
                "UPDATE files SET parent=?,name=?,kind=?,size=?,ready=1,hash=? WHERE id=?",
                params![
                    parent,
                    leaf,
                    kind,
                    e.size,
                    (!dir).then_some(&e.hash),
                    old.id
                ],
            )?;
            c.execute("DELETE FROM missing WHERE file=?", [&old.id])?;
            if changed {
                c.execute(
                    "UPDATE files SET shared=0,source='',expected='',created=? WHERE id=?",
                    params![e.time, old.id],
                )?;
                c.execute(
                    "UPDATE details SET meta='',shot=NULL WHERE file=?",
                    [&old.id],
                )?;
                native::key(&old.id)?;
                derivative::clear(app, &old.id)?;
                let thumb = app.root.join("thumb").join(&old.id);
                if native::plain(&thumb)?.is_some() {
                    fs::remove_file(thumb)?;
                }
            }
            old.id.clone()
        } else {
            n.added += 1;
            let id = random();
            c.execute("INSERT INTO files(id,uid,parent,name,kind,size,created,hash,source,expected) VALUES(?,?,?,?,?,?,?,?,'','')",params![id,uid,parent,leaf,kind,e.size,e.time,(!dir).then_some(&e.hash)])?;
            id
        };
        if dir {
            parents.insert(path.clone(), id);
        } else {
            if e.pool == "local" {
                c.execute("DELETE FROM locations WHERE file=?", [&id])?;
            } else {
                c.execute(
                    "INSERT OR REPLACE INTO locations VALUES(?,?)",
                    params![id, e.pool],
                )?;
            }
            if refresh && kind == "image" {
                studio::index(app, c, &id)?;
            }
        }
    }
    for (i, old) in before.iter().enumerate() {
        if !matched.contains(&i) && !old.missing {
            n.missing += 1;
            c.execute("UPDATE files SET shared=0 WHERE id=?", [&old.id])?;
            c.execute(
                "INSERT INTO missing VALUES(?,?)",
                params![old.id, old.path.to_str().context("无效路径")?],
            )?;
        }
    }
    ensure!(!c.has("SELECT 1 FROM files f JOIN missing m ON f.parent=m.file WHERE f.uid=? AND f.ready=1 AND f.trash=0",[uid])?,Client("包含密封包的目录已被移走，请先恢复目录再扫描"));
    Ok(())
}
