use super::*;
use std::collections::BTreeMap;
use studio::items;
pub type Pools = BTreeMap<String, PathBuf>;

pub fn pools(root: &std::path::Path) -> Result<Pools> {
    let mut map = Pools::new();
    map.insert("local".into(), root.to_path_buf());
    if let Ok(value) = env::var("QIYUN_POOLS") {
        let extra: Pools = serde_json::from_str(&value)?;
        for (name, path) in extra {
            ensure!(
                !name.is_empty()
                    && name != "local"
                    && name.len() <= 64
                    && name
                        .chars()
                        .all(|c| c.is_alphanumeric() || "-_".contains(c)),
                "存储池名无效"
            );
            ensure!(
                path.is_absolute() && path.is_dir(),
                if crate::english_console() {
                    format!("Pool {name} requires an absolute mounted path")
                } else {
                    format!("存储池 {name} 需要已挂载的绝对目录")
                }
            );
            native::plain(&path)?;
            let dir = path.join("qiyun-files");
            if native::plain(&dir)?.is_none() {
                fs::create_dir(&dir)?;
            }
            let canon = dir.canonicalize()?;
            for value in map.values() {
                let other = value.canonicalize()?;
                ensure!(
                    !canon.starts_with(&other) && !other.starts_with(&canon),
                    "存储池路径重叠"
                );
            }
            map.insert(name, dir);
        }
    }
    Ok(map)
}
impl App {
    pub fn pool(&self, name: &str) -> Result<&PathBuf> {
        self.pools
            .get(name)
            .ok_or_else(|| Client("存储池未配置，请检查 QIYUN_POOLS").into())
    }
    pub fn current(&self, c: &Connection) -> Result<String> {
        Ok(
            c.query_row("SELECT value FROM config WHERE key='write'", [], |r| {
                r.get(0)
            })
            .optional()?
            .unwrap_or_else(|| "local".into()),
        )
    }
    pub fn blob(&self, c: &Connection, id: &str) -> Result<PathBuf> {
        native::blob(self, c, id)
    }
}
pub fn handle(app: &App, c: &Connection, user: &User, v: &Value) -> Result<Value> {
    ensure!(user.admin, Client("需要管理员权限"));
    let a = strval(v, "action");
    let id = strval(v, "id");
    match a {
        "ops" => {
            let stats = items(
                c,
                "SELECT CASE WHEN trash>0 THEN 'trash' ELSE kind END kind,count(*) total,sum(size) bytes FROM files WHERE ready=1 AND kind<>'folder' GROUP BY 1",
                [],
            )?;
            let devices = items(
                c,
                "SELECT s.id,device,u.name,until,coalesce(last,0) last,s.id=?1 current FROM sessions s JOIN users u ON u.id=s.uid LEFT JOIN seen ON seen.sid=s.id WHERE until>?2 ORDER BY last DESC",
                params![user.sid, now()],
            )?;
            let logs = items(
                c,
                "SELECT e.seq,e.at,u.name,e.action FROM events e JOIN users u ON e.actor=u.id ORDER BY seq DESC LIMIT 150",
                [],
            )?;
            let links = items(
                c,
                "SELECT t.id,t.expires,t.hits,t.burn,f.size,u.name FROM tickets t JOIN files f ON f.id=t.file JOIN users u ON u.id=f.uid WHERE expires>? ORDER BY t.rowid DESC",
                [now()],
            )?;
            let members = items(
                c,
                "SELECT u.name,u.admin,EXISTS(SELECT 1 FROM managed_members WHERE uid=u.id) managed,coalesce(sum(f.size),0) bytes FROM users u LEFT JOIN files f ON u.id=f.uid AND f.ready=1 GROUP BY u.id",
                [],
            )?;
            let mut pools = Vec::new();
            for (name, dir) in app.pools.iter() {
                let used:i64=c.query_row("SELECT coalesce(sum(size),0) FROM files f LEFT JOIN locations l ON f.id=l.file WHERE ready=1 AND coalesce(pool,'local')=?",[name],|r|r.get(0))?;
                pools.push(json!({"name":name,"used":used,"free":fs2::available_space(dir).ok(),"total":fs2::total_space(dir).ok()}));
            }
            let history = items(
                c,
                "SELECT date(created,'unixepoch','localtime') day, sum(size) bytes,count(*) n FROM files WHERE ready=1 AND kind<>'folder' AND created>=? GROUP BY day ORDER BY day",
                [now() - 86400 * 15],
            )?;
            let pending: i64 =
                c.query_row("SELECT count(*) FROM files WHERE ready=0", [], |r| r.get(0))?;
            Ok(
                json!({"pairings":pair::pending(c,user)?,"members":members,"stats":stats,"devices":devices,"events":logs,"links":links,"pools":pools,"default":app.current(c)?,"history":history,"pending":pending}),
            )
        }
        "evict" => {
            let sid = v["session"].as_i64().unwrap_or(0);
            ensure!(sid != user.sid, Client("当前设备请使用退出登录"));
            c.execute("DELETE FROM sessions WHERE id=?", [sid])?;
            Ok(json!({}))
        }
        "disableLink" => {
            c.execute("DELETE FROM tickets WHERE id=?", [id])?;
            Ok(json!({}))
        }
        "poolTest" | "poolDefault" => {
            let dir = app.pool(id)?;
            let start = std::time::Instant::now();
            let path = dir.join(format!(".probe-{}", random()));
            let bytes = vec![42u8; 1048576];
            fs::write(&path, &bytes)?;
            let got = fs::read(&path);
            fs::remove_file(path)?;
            ensure!(got? == bytes, Client("读写校验失败"));
            if a == "poolDefault" {
                c.execute("INSERT OR REPLACE INTO config VALUES('write',?)", [id])?;
            }
            Ok(json!({"ms":start.elapsed().as_millis()}))
        }
        "scrub" => {
            let _permit = app
                .images
                .try_acquire()
                .map_err(|_| Client("正在处理图片或执行巡检，请稍后再试"))?;
            let mut n = 0;
            let mut bad = 0;
            for row in items(
                c,
                "SELECT id,hash FROM files WHERE ready=1 AND kind<>'folder' ORDER BY random() LIMIT 10",
                [],
            )? {
                let path = app.blob(c, strval(&row, "id"))?;
                let sum = fs::File::open(path)
                    .ok()
                    .and_then(|f| library::checksum(f).ok());
                if sum.as_deref() != row["hash"].as_str() {
                    bad += 1
                }
                n += 1;
            }
            Ok(json!({"total":n,"bad":bad}))
        }
        "clean" => {
            library::clean(app, c)?;
            let expired = c.execute("DELETE FROM tickets WHERE expires<=?", [now()])?;
            let expired_sessions = c.execute("DELETE FROM sessions WHERE until<=?", [now()])?;
            Ok(json!({"tickets":expired,"sessions":expired_sessions}))
        }
        _ => bail!(Client("操作无效")),
    }
}
