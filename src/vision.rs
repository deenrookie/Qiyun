use super::*;
use std::{
    io::{BufRead, BufReader, Write},
    process::{Child, ChildStdin, ChildStdout, Stdio},
    sync::{LazyLock, Mutex},
    time::Duration,
};
use studio::items;
const PROGRAM: &str = include_str!("../scripts/vision.py");
static ACTIVE: Mutex<Option<i64>> = Mutex::new(None);
static SEARCH: Mutex<()> = Mutex::new(());
static MODELS: LazyLock<Option<PathBuf>> = LazyLock::new(|| {
    env::var_os("QIYUN_MODELS").map(PathBuf::from).filter(|d| {
        d.is_absolute()
            && ["clip.onnx", "tokenizer.json", "sface.onnx", "yunet.onnx"]
                .iter()
                .all(|name| d.join(name).is_file())
    })
});
fn available() -> bool {
    MODELS.is_some() && derivative::python().is_some()
}
struct Worker {
    child: Child,
    input: ChildStdin,
    output: BufReader<ChildStdout>,
}
impl Drop for Worker {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}
impl Worker {
    fn new(mode: &str) -> Result<Self> {
        let mut child =
            derivative::command(&derivative::python().ok_or(Client("请配置本地智能组件"))?)
                .args(["-I", "-c", PROGRAM])
                .arg(MODELS.as_ref().ok_or(Client("未安装智能模型"))?)
                .arg(mode)
                .env("OMP_NUM_THREADS", "2")
                .env("OPENBLAS_NUM_THREADS", "1")
                .stdin(Stdio::piped())
                .stdout(Stdio::piped())
                .spawn()?;
        Ok(Self {
            input: child.stdin.take().unwrap(),
            output: BufReader::new(child.stdout.take().unwrap()),
            child,
        })
    }
    fn send(&mut self, payload: Value) -> Result<Value> {
        writeln!(self.input, "{}", payload)?;
        self.input.flush()?;
        let mut line = String::new();
        ensure!(
            self.output.read_line(&mut line)? > 0,
            Client("分析组件未启动，请检查依赖和模型")
        );
        Ok(serde_json::from_str(&line)?)
    }
}
fn vector(v: &Value, len: usize) -> Result<Vec<f32>> {
    let a: Vec<f32> = serde_json::from_value(v.clone())?;
    ensure!(
        a.len() == len && a.iter().all(|n| n.is_finite()),
        "无效向量"
    );
    Ok(a)
}
fn pack(v: &[f32]) -> Vec<u8> {
    v.iter().flat_map(|n| n.to_le_bytes()).collect()
}
fn unpack(bytes: Vec<u8>) -> Vec<f32> {
    bytes
        .chunks_exact(4)
        .map(|n| f32::from_le_bytes(n.try_into().unwrap()))
        .collect()
}
fn dot(a: &[f32], b: &[f32]) -> f32 {
    a.iter().zip(b).map(|(a, b)| a * b).sum()
}
fn save(tx: &Connection, u: i64, id: &str, hash: &str, result: &Value) -> Result<()> {
    let failed = result.get("error").is_some();
    let feature = if failed {
        vec![]
    } else {
        pack(&vector(&result["vector"], 512)?)
    };
    let existing = tx.has("SELECT 1 FROM vision WHERE file=? AND failed=0", [id])?;
    if !existing {
        tx.execute(
            "INSERT OR REPLACE INTO vision(file,hash,body,vector,failed) VALUES(?,?,?,?,?)",
            params![id, hash, strval(result, "text"), feature, failed],
        )?;
    }
    if failed && existing {
        tx.execute("UPDATE vision SET failed=1 WHERE file=?", [id])?;
    }
    if !failed {
        let data = &result["metrics"];
        let colors: Vec<u8> = serde_json::from_value(data["color"].clone())?;
        tx.execute(
            "INSERT OR REPLACE INTO metrics VALUES(?,?,?,?,?,?,?)",
            params![
                id,
                strval(data, "signature"),
                colors,
                data["quality"].as_f64(),
                strval(data, "category"),
                data["aspect"].as_f64(),
                data["sharpness"].as_f64()
            ],
        )?;
    }
    if existing {
        return Ok(());
    }
    let Some(faces) = result["faces"].as_array() else {
        return Ok(());
    };
    for face in faces {
        let feature = vector(&face["vector"], 128)?;
        let mut best = None;
        let mut score = 0.46f32;
        let mut q=tx.prepare("SELECT h.person,h.feature FROM faces h JOIN people p ON p.id=h.person JOIN files f ON f.id=h.file WHERE p.uid=? AND f.ready=1 AND f.trash=0 AND h.file<>? AND NOT EXISTS(SELECT 1 FROM faces here WHERE here.file=?2 AND here.person=h.person)")?;
        let mut rows = q.query(params![u, id])?;
        while let Some(row) = rows.next()? {
            let similarity = dot(&feature, &unpack(row.get(1)?));
            if similarity > score {
                score = similarity;
                best = Some(row.get::<_, String>(0)?);
            }
        }
        let person = best.unwrap_or_else(random);
        tx.execute(
            "INSERT OR IGNORE INTO people(id,uid) VALUES(?,?)",
            params![person, u],
        )?;
        tx.execute(
            "INSERT INTO faces(person,file,feature,rect) VALUES(?,?,?,?)",
            params![person, id, pack(&feature), face["rect"].to_string()],
        )?;
    }
    Ok(())
}
fn batch(app: &App, c: &mut Connection, u: i64, session: &str) -> Result<()> {
    let pending = items(
        c,
        "SELECT f.id,f.hash FROM files f LEFT JOIN vision v ON v.file=f.id AND v.hash=f.hash WHERE f.uid=? AND f.kind='image' AND f.ready=1 AND f.trash=0 AND (v.file IS NULL OR (v.failed=0 AND NOT EXISTS(SELECT 1 FROM metrics mt WHERE mt.file=f.id))) ORDER BY f.rowid DESC LIMIT 128",
        [u],
    )?;
    if pending.is_empty() {
        return Ok(());
    }
    let mut worker = Worker::new("scan")?;
    for item in pending {
        if !c.has(
            "SELECT 1 FROM vision_accounts WHERE uid=? AND session=?",
            params![u, session],
        )? {
            break;
        }
        let id = strval(&item, "id");
        let hash = strval(&item, "hash");
        let result = match app.blob(c, id) {
            Ok(path) => worker.send(json!({"path":path}))?,
            Err(_) => json!({"error":"missing"}),
        };
        let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
        if tx.has("SELECT 1 FROM files f JOIN vision_accounts a ON f.uid=a.uid WHERE f.uid=? AND a.session=? AND f.id=? AND f.hash=? AND kind='image' AND ready=1 AND trash=0",params![u,session,id,hash])?{
       save(&tx,u,id,hash,&result)?;
    }
        tx.commit()?;
    }
    Ok(())
}
fn request(app: &App, u: i64) -> Result<()> {
    ensure!(available(), Client("服务器尚未配置智能组件"));
    let mut active = ACTIVE.lock().unwrap();
    if active.is_some() {
        return Ok(());
    }
    *active = Some(u);
    let app = app.clone();
    std::thread::spawn(move || {
        let task = || -> Result<()> {
            let mut c = app.db()?;
            let session: Option<String> = c
                .query_row(
                    "SELECT session FROM vision_accounts WHERE uid=?",
                    [u],
                    |r| r.get(0),
                )
                .optional()?;
            if let Some(session) = session {
                if let Err(e) = batch(&app, &mut c, u, &session) {
                    c.execute("UPDATE vision_accounts SET error='智能组件运行失败，请检查安装后重试' WHERE uid=? AND session=?",params![u,session])?;
                    return Err(e);
                }
            }
            Ok(())
        };
        if let Err(e) = task() {
            eprintln!("vision: {e}");
        }
        *ACTIVE.lock().unwrap() = None;
    });
    Ok(())
}
pub fn monitor(app: App) {
    if !available() {
        return;
    }
    std::thread::spawn(move || {
        let mut last = -1;
        loop {
            std::thread::sleep(Duration::from_secs(12));
            if ACTIVE.lock().unwrap().is_some() {
                continue;
            }
            if let Ok(c)=app.db() && let Ok(u)=c.query_row("SELECT uid FROM vision_accounts a WHERE error='' AND EXISTS(SELECT 1 FROM files f LEFT JOIN vision v ON v.file=f.id AND v.hash=f.hash WHERE f.uid=a.uid AND f.kind='image' AND f.ready=1 AND f.trash=0 AND (v.file IS NULL OR (v.failed=0 AND NOT EXISTS(SELECT 1 FROM metrics mt WHERE mt.file=f.id)))) ORDER BY uid<=?,uid LIMIT 1",[last],|r|r.get::<_,i64>(0)){
        last=u;let _=request(&app,u);
      }
        }
    });
}
pub fn rank(c: &Connection, u: i64, query: &str) -> Result<()> {
    ensure!(
        !query.trim().is_empty() && query.chars().count() <= 100,
        Client("请用 1 至 100 字描述画面")
    );
    ensure!(
        c.has("SELECT 1 FROM vision_accounts WHERE uid=?", [u])?,
        Client("请先在探索中开启智能索引")
    );
    let _guard = SEARCH
        .try_lock()
        .map_err(|_| Client("正在进行其他语义搜索，请稍候"))?;
    let r = Worker::new("query")?.send(json!({"query":query}))?;
    let q = vector(&r["vector"], 512)?;
    let mut stmt=c.prepare("SELECT f.id,v.vector FROM vision v JOIN files f ON f.id=v.file AND f.hash=v.hash WHERE f.uid=? AND f.ready=1 AND f.trash=0 AND f.kind='image' AND v.failed=0")?;
    let rows = stmt.query_map([u], |r| {
        Ok((r.get::<_, String>(0)?, dot(&q, &unpack(r.get(1)?))))
    })?;
    let mut result = rows.collect::<rusqlite::Result<Vec<_>>>()?;
    result.sort_by(|a, b| b.1.total_cmp(&a.1));
    c.execute_batch("CREATE TEMP TABLE ranked(id TEXT PRIMARY KEY,position INTEGER)")?;
    let mut insert = c.prepare("INSERT INTO ranked VALUES(?,?)")?;
    for (i, (id, _)) in result.iter().take(100).enumerate() {
        insert.execute(params![id, i as i64])?;
    }
    Ok(())
}
pub fn api(app: &App, c: &mut Connection, u: i64, v: &Value) -> Result<Value> {
    match strval(v, "action") {
        "visionStart" => {
            ensure!(available(), Client("服务器尚未配置智能组件"));
            let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
            tx.execute("INSERT INTO vision_accounts(uid,session) VALUES(?,?) ON CONFLICT(uid) DO UPDATE SET error=''",params![u,random()])?;
            tx.execute(
                "DELETE FROM vision WHERE failed=1 AND file IN(SELECT id FROM files WHERE uid=?)",
                [u],
            )?;
            tx.commit()?;
            request(app, u)?;
        }
        "visionClear" => {
            let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
            tx.execute("DELETE FROM vision_accounts WHERE uid=?", [u])?;
            tx.execute(
                "DELETE FROM vision WHERE file IN(SELECT id FROM files WHERE uid=?)",
                [u],
            )?;
            tx.execute("DELETE FROM people WHERE uid=?", [u])?;
            tx.commit()?;
        }
        "personName" => {
            let name = strval(v, "name").trim();
            ensure!(name.chars().count() <= 50, Client("名称最多 50 字"));
            ensure!(
                c.execute(
                    "UPDATE people SET name=? WHERE id=? AND uid=?",
                    params![name, strval(v, "id"), u]
                )? == 1,
                Client("找不到人物")
            );
        }
        "personMerge" => {
            let from = strval(v, "id");
            let to = strval(v, "to");
            let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
            ensure!(from!=to&&tx.has("SELECT count(*)=2 FROM people WHERE id IN (?,?) AND uid=? HAVING count(*)=2",params![from,to,u])?,Client("请选择自己图库中的两个人物"));
            tx.execute(
                "UPDATE faces SET person=? WHERE person=?",
                params![to, from],
            )?;
            tx.execute("DELETE FROM people WHERE id=?", [from])?;
            tx.commit()?;
        }
        _ => {}
    }
    let error: Option<String> = c
        .query_row("SELECT error FROM vision_accounts WHERE uid=?", [u], |r| {
            r.get(0)
        })
        .optional()?;
    let (total,done,failed):(i64,i64,i64)=c.query_row("SELECT count(*),count(CASE WHEN v.failed=1 OR EXISTS(SELECT 1 FROM metrics mt WHERE mt.file=f.id) THEN 1 END),coalesce(sum(v.failed),0) FROM files f LEFT JOIN vision v ON v.file=f.id AND v.hash=f.hash WHERE f.uid=? AND f.trash=0 AND f.kind='image' AND ready=1",[u],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?)))?;
    let people = items(
        c,
        "SELECT p.id,p.name,h.file cover,h.rect,count(distinct h.file) total FROM people p JOIN faces h ON h.person=p.id JOIN files f ON f.id=h.file WHERE p.uid=? AND f.uid=?1 AND f.trash=0 AND f.ready=1 AND f.kind='image' GROUP BY p.id ORDER BY total DESC,p.rowid",
        [u],
    )?;
    Ok(
        json!({"available":available(),"enabled":error.is_some(),"error":error,"active":*ACTIVE.lock().unwrap()==Some(u),"total":total,"done":done,"failed":failed,"people":people}),
    )
}
