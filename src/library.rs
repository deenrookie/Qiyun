use super::*;
use rusqlite::TransactionBehavior::Immediate;
use std::io::Read;

use native::valid;
fn folder(c: &Connection, u: i64, id: &str) -> Result<()> {
    ensure!(
        id.is_empty()
            || c.has(
                "SELECT 1 FROM files WHERE uid=? AND id=? AND kind='folder' AND trash=0 AND ready=1",
                params![u, id]
            )?,
        Client("目标目录不存在")
    );
    Ok(())
}
fn unique(c: &Connection, u: i64, parent: &str, name: &str, except: &str) -> Result<String> {
    let mut q =
        c.prepare("SELECT 1 FROM files WHERE uid=? AND parent=? AND name=? AND trash=0 AND ready<>2 AND id<>?")?;
    let (base, ext) = name
        .rfind('.')
        .filter(|&i| i > 0)
        .map(|i| name.split_at(i))
        .unwrap_or((name, ""));
    for i in 0..10000 {
        let candidate = if i == 0 {
            name.into()
        } else {
            format!("{base} ({i}){ext}")
        };
        if !q.exists(params![u, parent, candidate, except])? {
            return Ok(candidate);
        }
    }
    bail!(Client("同名文件过多"))
}
fn mkdir(
    app: &App,
    c: &Connection,
    u: i64,
    parent: &str,
    name: &str,
    reuse: bool,
) -> Result<String> {
    valid(name)?;
    if let Some((id, kind)) = c
        .query_row(
            "SELECT id,kind FROM files WHERE uid=? AND parent=? AND name=? AND trash=0 AND ready<>2",
            params![u, parent, name],
            |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
        )
        .optional()?
    {
        ensure!(reuse && kind == "folder", Client("已有同名项目"));
        return Ok(id);
    }
    let id = random();
    c.execute(
        "INSERT INTO files(id,uid,parent,name,kind,size,created) VALUES(?,?,?,?,'folder',0,?)",
        params![id, u, parent, name, now()],
    )?;
    native::make_folder(app, c, &id)?;
    Ok(id)
}
// Calendar buckets use the viewing device's UTC offset. Only counts and a cover
// travel with the index. All actual media are read through the normal owner query.
fn zone(v: &Value) -> i64 {
    v["utcMinutes"].as_i64().unwrap_or(0).clamp(-720, 840) * 60
}
fn calendar(c: &Connection, u: i64, v: &Value) -> Result<Value> {
    let mut stmt=c.prepare("WITH shots AS (
        SELECT f.id,f.rowid AS seq,coalesce(d.shot,f.created) AS stamp
        FROM files f LEFT JOIN details d ON d.file=f.id
        WHERE f.uid=?1 AND f.ready=1 AND f.trash=0 AND f.kind IN ('image','video')
        AND (?2='timeline' OR f.kind=?2)
    ), dated AS (
        SELECT id,seq,stamp,date(stamp+?3,'unixepoch') AS day FROM shots
    ), buckets AS (
        SELECT id,seq,stamp,substr(day,1,7) AS bucket FROM dated
        UNION ALL SELECT id,seq,stamp,'today' FROM dated WHERE substr(day,6)=substr(?4,6) AND substr(day,1,4)<substr(?4,1,4)
    ), ranked AS (
        SELECT id,bucket,count(*) OVER(PARTITION BY bucket) AS amount,
        row_number() OVER(PARTITION BY bucket ORDER BY stamp DESC, seq DESC) AS pos FROM buckets
    ) SELECT bucket,id,amount FROM ranked WHERE pos=1 ORDER BY bucket DESC")?;
    let filter = match strval(v, "mode") {
        "image" => "image",
        "video" => "video",
        _ => "timeline",
    };
    let mut rows = stmt.query(params![u, filter, zone(v), strval(v, "today")])?;
    let mut months = Vec::new();
    let mut offset = 0i64;
    let mut today = Value::Null;
    while let Some(r) = rows.next()? {
        let name: String = r.get(0)?;
        let count: i64 = r.get(2)?;
        let row = json!({"key":name,"id":r.get::<_,String>(1)?,"count":count,"offset":offset});
        if name == "today" {
            today = row;
        } else {
            months.push(row);
            offset += count;
        }
    }
    Ok(json!({"profile":profile(),"months":months,"today":today,"total":offset}))
}
fn list(c: &Connection, u: i64, v: &Value) -> Result<Value> {
    let mode = strval(v, "mode");
    let parent = strval(v, "parent");
    if mode == "semantic" {
        vision::rank(c, u, parent)?;
    } else if mode == "story" {
        stories::select(c, u, v)?;
    }
    let filter = match mode {
        "semantic" | "story" => {
            "uid=?1 AND trash=0 AND kind='image' AND f.id IN (SELECT id FROM ranked)"
        }
        "person" => {
            "uid=?1 AND trash=0 AND kind='image' AND f.id IN (SELECT h.file FROM faces h JOIN people p ON p.id=h.person WHERE h.person=?2 AND p.uid=?1)"
        }
        "ocr" => {
            "uid=?1 AND trash=0 AND kind='image' AND length(trim(?2))>0 AND f.id IN (SELECT file FROM vision WHERE instr(lower(body),lower(?2))>0)"
        }
        "category" => {
            "uid=?1 AND trash=0 AND kind='image' AND f.id IN (SELECT file FROM metrics WHERE category=?2)"
        }
        "best" => {
            "uid=?1 AND trash=0 AND kind='image' AND f.id IN (SELECT candidate FROM (SELECT x.id candidate,row_number() OVER(PARTITION BY date(coalesce(t.shot,x.created),'unixepoch','localtime') ORDER BY x.starred DESC,m.quality DESC,x.size DESC,x.rowid) rank FROM metrics m JOIN files x ON x.id=m.file LEFT JOIN details t ON t.file=x.id WHERE x.uid=?1 AND x.ready=1 AND x.trash=0 AND x.kind='image') WHERE rank=1)"
        }
        "timeline" => "uid=?1 AND trash=0 AND kind IN ('image','video')",
        "located" => {
            "uid=?1 AND trash=0 AND kind='image' AND json_extract(nullif(d.meta,''),'$.lat') IS NOT NULL"
        }
        "album" => {
            "trash=0 AND f.id IN (SELECT file FROM members m JOIN albums a ON a.id=m.album WHERE m.album=?2 AND (a.owner=?1 OR (f.kind IN ('image','video') AND EXISTS(SELECT 1 FROM album_roles r WHERE r.uid=?1 AND r.album=m.album))))"
        }
        "sealed" => "uid=?1 AND trash=0 AND kind='sealed'",
        "family" => "f.shared=1 AND trash=0",
        "trash" => "uid=?1 AND trash>0",
        "recent" => "uid=?1 AND trash=0 AND kind<>'folder'",
        "folders" => "uid=?1 AND parent=?2 AND trash=0 AND kind='folder'",
        "star" => "uid=?1 AND starred=1 AND trash=0",
        "image" | "video" | "audio" | "doc" => "uid=?1 AND kind=?3 AND trash=0",
        "search" => "uid=?1 AND trash=0",
        _ => {
            folder(c, u, parent)?;
            "uid=?1 AND parent=?2 AND trash=0"
        }
    };
    let period = match strval(v, "period") {
        "" => "",
        "today" => {
            " AND strftime('%m-%d',coalesce(d.shot,created)+?6,'unixepoch')=substr(?7,6) AND strftime('%Y',coalesce(d.shot,created)+?6,'unixepoch')<substr(?7,1,4)"
        }
        _ => " AND strftime('%Y-%m',coalesce(d.shot,created)+?6,'unixepoch')=?7",
    };
    let limit = match mode {
        "recent" => 50,
        "folders" => -1,
        _ => 200,
    };
    let skip = v["skip"].as_i64().unwrap_or(0).max(0);
    let search = strval(v, "search");
    let order = if matches!(mode, "semantic" | "story") {
        "(SELECT position FROM ranked WHERE id=f.id)"
    } else {
        match strval(v, "sort") {
            "name" => "kind='folder' DESC,f.name,f.id",
            "shot" => "coalesce(d.shot,created) DESC,f.rowid DESC",
            "size" => "size DESC,f.id",
            _ => "trash DESC,created DESC,f.rowid DESC",
        }
    };
    // Sort only row IDs and order keys. Expand EXIF, names and Live Photo
    // relationships for the selected page, never for the entire library.
    // The scalar count and page share one SQLite snapshot during uploads.
    let terms = if search.is_empty() {
        ""
    } else {
        " AND instr(lower(f.name || ' ' || coalesce(d.meta,'') || ' ' ||
          CASE WHEN uid=?1 THEN coalesce(d.note,'') ELSE '' END || ' ' ||
          date(coalesce(d.shot,created),'unixepoch','localtime')),lower(?4))>0"
    };
    let predicate = format!("ready=1 AND {filter}{period}{terms}");
    let count_join = if !period.is_empty() || !terms.is_empty() || mode == "located" {
        "LEFT JOIN details d ON d.file=f.id"
    } else {
        ""
    };
    let sql = format!(
        "SELECT f.id,f.name,parent,kind,size,created,CASE WHEN uid=?1 THEN starred ELSE 0 END,shared,trash,hash,uid=?1,u.name,(SELECT count(*) FROM files f {count_join} WHERE {predicate}),d.meta,coalesce(d.shot,created),CASE WHEN uid=?1 THEN d.note END,CASE WHEN f.uid=?1 AND f.kind='image' AND lp.photo IS NOT NULL THEN clip.clip_id
          WHEN f.uid=?1 AND f.kind='image' AND lower(substr(f.name,-4)) IN ('.jpg','heic','heif','jpeg') THEN (SELECT pair.id FROM files pair WHERE pair.uid=?1 AND pair.parent=f.parent AND pair.name=substr(f.name,1,length(f.name)-CASE lower(substr(f.name,-4)) WHEN '.jpg' THEN 4 ELSE 5 END)||'.mov' AND pair.kind='video' AND pair.ready=1 AND pair.ready<>2 AND pair.trash=0 AND NOT EXISTS(SELECT 1 FROM live_pairs linked WHERE linked.movie=pair.id) LIMIT 1) END
          FROM files f JOIN users u ON u.id=f.uid LEFT JOIN details d ON d.file=f.id
          LEFT JOIN live_pairs lp ON lp.photo=f.id
          LEFT JOIN (SELECT id AS clip_id,parent AS clip_parent,uid AS clip_owner FROM files WHERE kind='video' AND ready=1 AND trash=0) clip
          ON clip.clip_id=lp.movie AND clip.clip_parent=f.parent AND clip.clip_owner=f.uid
          WHERE f.rowid IN (
              SELECT f.rowid FROM files f LEFT JOIN details d ON d.file=f.id
              WHERE {predicate} ORDER BY {order} LIMIT {limit} OFFSET ?5
          ) ORDER BY {order}"
    );
    let mut q = c.prepare(&sql)?;
    let mut total = 0i64;
    let seconds = zone(v);
    let target = if strval(v, "period") == "today" {
        strval(v, "today")
    } else {
        strval(v, "period")
    };
    let mut values: Vec<&dyn rusqlite::ToSql> = vec![&u, &parent, &mode, &search, &skip];
    if !period.is_empty() {
        values.extend([&seconds as &dyn rusqlite::ToSql, &target]);
    }
    let codecs = derivative::capabilities();
    let has_video = codecs["video"] == true;
    let rows=q.query_map(values.as_slice(),|r|{
 total=r.get(12)?;
 let mut meta=r.get::<_,Option<String>>(13)?.and_then(|s|serde_json::from_str::<Value>(&s).ok()).unwrap_or(json!({}));
 if router_mode(){meta["motion"]=json!(false);}
 Ok(json!({"coverV1":true,"lite":router_mode(),"transcode":has_video&&r.get::<_,String>(3)?=="video","special":codecs["photo"] == true && derivative::special(&r.get::<_,String>(1)?),"motionId":r.get::<_,Option<String>>(16)?,"meta":meta,"shot":r.get::<_,i64>(14)?,"note":r.get::<_,Option<String>>(15)?,"id":r.get::<_,String>(0)?,"name":r.get::<_,String>(1)?,"parent":r.get::<_,String>(2)?,"kind":r.get::<_,String>(3)?,"size":r.get::<_,i64>(4)?,"created":r.get::<_,i64>(5)?,"star":r.get::<_,bool>(6)?,"shared":r.get::<_,bool>(7)?,"trash":r.get::<_,i64>(8)?,"hash":r.get::<_,Option<String>>(9)?,"mine":r.get::<_,bool>(10)?,"owner":r.get::<_,String>(11)?}))
 })?.collect::<rusqlite::Result<Vec<_>>>()?;
    let mut path = Vec::new();
    let mut cur = if matches!(mode, "semantic" | "person" | "ocr") {
        String::new()
    } else {
        parent.to_owned()
    };
    while !cur.is_empty() {
        let Some((p, name)) = c
            .query_row(
                "SELECT parent,name FROM files WHERE id=? AND uid=? AND kind='folder' AND trash=0 AND ready=1",
                params![cur, u],
                |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
            )
            .optional()?
        else {
            break;
        };
        path.push(json!({"id":cur,"name":name}));
        cur = p;
    }
    path.reverse();
    Ok(json!({"items":rows,"total":if mode=="recent"{total.min(50)}else{total},"path":path}))
}
fn offset(app: &App, c: &Connection, id: &str) -> Result<u64> {
    match fs::metadata(app.blob(c, id)?) {
        Ok(m) => Ok(m.len()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(0),
        Err(e) => Err(e.into()),
    }
}
pub(crate) fn begin(app: &App, c: &Connection, u: i64, v: &Value) -> Result<Value> {
    let name = strval(v, "name");
    valid(name)?;
    let size = v["size"]
        .as_i64()
        .filter(|n| *n >= 0)
        .ok_or(Client("文件大小无效"))?;
    let expected = strval(v, "sha256");
    ensure!(
        expected.is_empty()
            || expected.len() == 64
                && expected
                    .bytes()
                    .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase()),
        Client("摘要格式无效")
    );
    let mut parent = strval(v, "parent").to_owned();
    folder(c, u, &parent)?;
    let mut source = String::new();
    if let Some(parts) = v["folders"].as_array() {
        ensure!(
            parts.len() <= 64 && !expected.is_empty() && parent.is_empty(),
            Client("备份参数错误")
        );
        source = digest(&json!([parts, name, expected]).to_string());
        if let Some((id,ready))=c.query_row("SELECT id,ready FROM files WHERE uid=? AND source=? AND trash=0 AND ready<>2 AND size=? ORDER BY ready DESC LIMIT 1",params![u,source,size],|r|Ok((r.get::<_,String>(0)?,r.get::<_,bool>(1)?))).optional()?{
 let pos=offset(app,c,&id)?;
 ensure!(!ready || (app.blob(c,&id)?.is_file() && pos==size as u64),Client("云端原件缺失或长度异常，请联系管理员执行校验"));
 if ready {ensure!(checksum(fs::File::open(app.blob(c,&id)?)?)?==expected, Client("云端文件已改变，请先重新扫描"));}
 return Ok(json!({"id":id,"offset":pos,"done":ready}))
 }
        for part in parts {
            parent = mkdir(app, c, u, &parent, part.as_str().unwrap_or_default(), true)?;
        }
        // Include the exact predicate of the partial names index. Otherwise SQLite
        // scans every file belonging to this user for each incoming original.
        if v["sealed"]!=true && let Some(existing)=c.query_row(
            "SELECT id FROM files WHERE uid=? AND parent=? AND name=? AND size=? AND hash=? AND trash=0 AND ready<>2 AND ready=1 AND kind<>'sealed'",
            params![u,parent,name,size,expected],|r|r.get::<_,String>(0)).optional()?{
            ensure!(checksum(fs::File::open(app.blob(c,&existing)?)?)?==expected,Client("云端文件已改变，请先重新扫描"));
            return Ok(json!({"id":existing,"offset":size,"done":true}));
        }
    }
    let pool = app.current(c)?;
    ensure!(
        fs2::available_space(app.pool(&pool)?)? > size as u64 + 1024 * 1024,
        Client("可用空间不足")
    );
    let id = random();
    if pool != "local" {
        c.execute("INSERT INTO locations VALUES(?,?)", params![id, pool])?;
    }
    let n = unique(c, u, &parent, name, "")?;
    let kind = if v["sealed"].as_bool() == Some(true) {
        "sealed"
    } else {
        media::format(name).0
    };
    c.execute("INSERT INTO files(id,uid,parent,name,kind,size,created,ready,source,expected) VALUES(?,?,?,?,?,?,?,0,?,?)",params![id,u,parent,n,kind,size,now(),source,expected])?;
    if kind != "sealed" {
        let dest = native::relative(c, &id)?;
        for base in app.pools.values() {
            ensure!(
                native::plain(&native::checked(base, &dest, false)?)?.is_none(),
                Client("文件已存在，请重新扫描后再试")
            );
        }
    }
    if let Some(t) = v["modified"]
        .as_i64()
        .filter(|t| *t > 0 && *t <= now() + 86400)
    {
        c.execute(
            "INSERT INTO details(file,meta,shot) VALUES(?,'',?)",
            params![id, t],
        )?;
    }
    Ok(json!({"id":id,"offset":0,"done":false}))
}
pub async fn chunk(
    State(app): State<App>,
    Path(id): Path<String>,
    Query(p): Query<Position>,
    h: HeaderMap,
    req: axum::extract::Request,
) -> Response {
    if !h.contains_key("x-qiyun") {
        return StatusCode::FORBIDDEN.into_response();
    }
    // Acquire before buffering the request body. Keep the permit through the disk write.
    use axum::extract::FromRequest;
    static ROUTER: Semaphore = Semaphore::const_new(2);
    static FULL: Semaphore = Semaphore::const_new(8);
    let uploads = if router_mode() { &ROUTER } else { &FULL };
    let permit =
        match tokio::time::timeout(std::time::Duration::from_secs(12), uploads.acquire()).await {
            Ok(Ok(slot)) => slot,
            _ => {
                return (
                    StatusCode::TOO_MANY_REQUESTS,
                    Json(json!({"error":"上传繁忙，请重试"})),
                )
                    .into_response();
            }
        };
    let b = match Bytes::from_request(req, &app).await {
        Ok(data) => data,
        Err(e) => return e.into_response(),
    };
    let disk = app.storage.write().await;
    tokio::task::spawn_blocking(move || -> Result<Json<Value>> {
        let _slot = (permit, disk);
        let c = app.db()?;
        let uid = auth(&c, &h)?.id;
        let mut slot = app.storage.stream(&id)?;
        let (size, has_checksum): (u64, bool) = c
            .query_row(
                "SELECT size,coalesce(expected,'')<>'' FROM files WHERE uid=? AND id=? AND ready=0",
                params![uid, id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?
            .ok_or(Client("上传任务不存在"))?;
        ensure!(
            !b.is_empty()
                && p.offset
                    .checked_add(b.len() as u64)
                    .is_some_and(|end| end <= size),
            Client("分块位置或长度错误")
        );
        let path = app.blob(&c, &id)?;
        let file = fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(&path)?;
        let end =
            storage::Rolling::append(&mut slot, &id, file, &path, &b, p.offset, has_checksum)?;
        Ok(Json(json!({"offset":end})))
    })
    .await
    .map_err(anyhow::Error::from)
    .and_then(|r| r)
    .map(IntoResponse::into_response)
    .unwrap_or_else(error)
}
#[derive(serde::Deserialize)]
pub struct Position {
    offset: u64,
}

fn finish(app: &App, c: &mut Connection, u: i64, id: &str) -> Result<Value> {
    // The upload stripe serializes append, finish and cancellation. No SQLite
    // write lock is held while waiting on storage or verifying a resumed file.
    let mut slot = app.storage.stream(id)?;
    let (size,expected,done,hash)=c.query_row("SELECT size,coalesce(expected,''),ready,hash FROM files WHERE uid=? AND id=? AND kind<>'folder' AND trash=0 AND ready<>2",params![u,id],|r|Ok((r.get::<_,u64>(0)?,r.get::<_,String>(1)?,r.get::<_,bool>(2)?,r.get::<_,Option<String>>(3)?))).optional()?.ok_or(Client("上传不存在"))?;
    if done {
        return Ok(json!({"sha256":hash}));
    }
    let path = app.blob(c, id)?;
    let file = fs::OpenOptions::new()
        .create(size == 0)
        .truncate(false)
        .read(true)
        .write(true)
        .open(&path)
        .map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                Client("文件尚未传完").into()
            } else {
                anyhow::Error::from(e)
            }
        })?;
    let stamp = storage::Stamp::read(file.metadata()?)?;
    ensure!(stamp.len == size, Client("文件尚未传完"));
    file.sync_all()?;
    let cached = slot.take().and_then(|s| s.complete(id, &stamp));
    let actual = match cached {
        Some(digest) if !expected.is_empty() => {
            drop(file);
            digest
        }
        _ => checksum(file)?,
    };
    if !expected.is_empty() && expected != actual {
        drop(slot);
        dispatch(app, c, u, &json!({"action":"cancel","id":id}))?;
        bail!(Client("内容校验失败，请重新上传"))
    }
    let tx = c.transaction_with_behavior(Immediate)?;
    ensure!(tx.has("SELECT 1 FROM files WHERE id=? AND uid=? AND size=? AND ready=0 AND trash=0 AND coalesce(expected,'')=?",
        params![id,u,size,expected])? && app.blob(&tx,id)? == path && storage::Stamp::read(fs::metadata(&path)?)? == stamp,
        Client("上传已取消"));
    let old = native::location(&tx, id)?;
    tx.execute(
        "UPDATE files SET ready=1,hash=?,created=? WHERE id=?",
        params![actual, now(), id],
    )?;
    let photo = tx.has("SELECT 1 FROM files WHERE id=? AND kind='image'", [id])?;
    if photo && router_mode() {
        tx.execute("INSERT INTO batch_index(file) VALUES(?)", [id])?;
    }
    studio::event(&tx, u, "finish");
    let mut moves = native::Moves::default();
    moves.plan(app, &tx, id, old)?;
    moves.commit(app, tx)?;
    app.covers.enqueue(id);
    drop(slot);
    if photo {
        if router_mode() {
            batch::wake();
        } else if let Err(e) = studio::index(app, c, id) {
            eprintln!("EXIF: {e}")
        }
    }
    Ok(json!({"sha256":actual}))
}
pub fn checksum(mut file: fs::File) -> Result<String> {
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 65536];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(format!("{:x}", hasher.finalize()))
}

// Used immediately before a device offers to move local media to its trash.
// An index match is only a candidate. Read the owner's current original on disk.
fn verified_copies(app: &App, c: &Connection, uid: i64, v: &Value) -> Result<Value> {
    let rows = v["copies"].as_array().ok_or(Client("需要待校验文件"))?;
    ensure!(
        (1..=64).contains(&rows.len()),
        Client("一次可校验 1 至 64 个文件")
    );
    let sql = "SELECT 1 FROM files WHERE id=?1 AND uid=?2 AND ready=1 AND trash=0
               AND kind NOT IN ('folder','sealed') AND size=?3 AND hash=?4";
    let mut verified = Vec::new();
    for row in rows {
        let id = strval(row, "id");
        let hash = strval(row, "hash");
        let size = row["size"]
            .as_u64()
            .filter(|s| *s > 0 && *s <= i64::MAX as u64)
            .ok_or(Client("大小无效"))?;
        native::key(id)?;
        ensure!(
            hash.len() == 64 && hash.bytes().all(|x| x.is_ascii_hexdigit()),
            Client("摘要无效")
        );
        let matches = || c.has(sql, params![id, uid, size, hash]);
        if !matches()? {
            continue;
        }
        let intact = (|| -> Result<bool> {
            let path = app.blob(c, id)?;
            let file = fs::File::open(&path)?;
            let before = file.metadata()?;
            if !before.is_file() || before.len() != size || checksum(file)? != hash {
                return Ok(false);
            }
            let after = fs::metadata(&path)?;
            Ok(after.len() == size
                && before.modified()? == after.modified()?
                && matches()?
                && app.blob(c, id)? == path)
        })()
        .unwrap_or(false);
        if intact {
            verified.push(id);
        }
    }
    Ok(json!({"verified":verified}))
}

pub fn verify(app: &App, c: &Connection) -> Result<()> {
    let check: String = c.query_row("PRAGMA integrity_check", [], |r| r.get(0))?;
    ensure!(
        check == "ok",
        if crate::english_console() {
            format!("SQLite check failed: {check}")
        } else {
            format!("SQLite 校验失败 {check}")
        }
    );
    ensure!(!c.has("PRAGMA foreign_key_check", [])?, "索引关联异常");
    let missing: i64 = c.query_row("SELECT count(*) FROM files WHERE ready=2", [], |r| r.get(0))?;
    if missing > 0 {
        if crate::english_console() {
            println!("{missing} missing items remain in history");
        } else {
            println!("另有 {missing} 项已标为磁盘缺失，仍保留历史记录");
        }
    }
    for row in studio::items(
        c,
        "SELECT id FROM files WHERE kind='folder' AND ready=1 AND trash=0",
        [],
    )? {
        let path = native::relative(c, strval(&row, "id"))?;
        let mut found = false;
        for base in app.pools.values() {
            found |= native::checked(base, &path, false)?.is_dir();
        }
        ensure!(
            found,
            if crate::english_console() {
                format!("Missing folder {}", path.display())
            } else {
                format!("缺少目录 {}", path.display())
            }
        );
    }
    let mut query = c.prepare("SELECT id,hash,size FROM files WHERE ready=1 AND kind<>'folder'")?;
    let mut rows = query.query([])?;
    let (mut count, mut errors) = (0, 0);
    while let Some(row) = rows.next()? {
        let id: String = row.get(0)?;
        let hash: String = row.get(1)?;
        let size: u64 = row.get(2)?;
        count += 1;
        let result = (|| -> Result<bool> {
            let file = fs::File::open(app.blob(c, &id)?)?;
            Ok(file.metadata()?.len() == size && checksum(file)? == hash)
        })();
        if !matches!(result, Ok(true)) {
            errors += 1;
            if crate::english_console() {
                eprintln!("Missing, unreadable or mismatched file {id}");
            } else {
                eprintln!("缺失、不可读或摘要不一致 文件 {id}");
            }
        }
    }
    if crate::english_console() {
        println!("Verified {count} originals, {errors} issues");
    } else {
        println!("已校验 {count} 个原件，异常 {errors} 个");
    }
    ensure!(errors == 0, "请从其他备份恢复异常原件");
    Ok(())
}
pub fn clean(app: &App, c: &Connection) -> Result<()> {
    let ids = c
        .prepare("SELECT id FROM garbage")?
        .query_map([], |r| r.get::<_, String>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    for id in ids {
        native::key(&id)?;
        let mut ok = true;
        for base in app.pools.values() {
            for dir in ["trash", "uploads"] {
                let path =
                    native::checked(base, &PathBuf::from(".qiyun").join(dir).join(&id), false)?;
                if let Some(m) = native::plain(&path)? {
                    ok &= if m.is_dir() {
                        fs::remove_dir(path)
                    } else {
                        fs::remove_file(path)
                    }
                    .is_ok();
                }
            }
        }
        ok &= derivative::clear(app, &id).is_ok();
        let thumb = app.root.join("thumb").join(&id);
        if thumb.exists() {
            ok &= fs::remove_file(thumb).is_ok();
        }
        if ok {
            c.execute("DELETE FROM garbage WHERE id=?", [&id])?;
            c.execute("DELETE FROM locations WHERE file=?", [id])?;
        }
    }
    Ok(())
}
pub fn dispatch(app: &App, c: &mut Connection, u: i64, v: &Value) -> Result<Value> {
    let a = strval(v, "action");
    let id = strval(v, "id");
    let parent = strval(v, "parent");
    let name = strval(v, "name");
    match a {
        "list" => return list(c, u, v),
        "calendar" => return calendar(c, u, v),
        "verifiedCopies" => return verified_copies(app, c, u, v),
        "finish" => return finish(app, c, u, id),
        "status" => {
            let tx = c.transaction()?;
            let ready: bool = tx
                .query_row(
                    "SELECT ready FROM files WHERE uid=? AND id=? AND ready<>2",
                    params![u, id],
                    |r| r.get(0),
                )
                .optional()?
                .ok_or(Client("找不到项目或无权限"))?;
            return Ok(json!({"offset":offset(app,&tx,id)?,"done":ready}));
        }
        "pending" => {
            let mut q=c.prepare("SELECT id,name,size,created FROM files WHERE uid=? AND ready=0 ORDER BY created DESC")?;
            let rows=q.query_map([u],|r|Ok(json!({"id":r.get::<_,String>(0)?,"name":r.get::<_,String>(1)?,"size":r.get::<_,i64>(2)?,"created":r.get::<_,i64>(3)?})))?.collect::<rusqlite::Result<Vec<_>>>()?;
            return Ok(json!(rows));
        }
        _ => (),
    }
    let _cancel = if a == "cancel" {
        Some(app.storage.stream(id)?)
    } else {
        None
    };
    let tx = c.transaction_with_behavior(Immediate)?;
    let mut moves = native::Moves::default();
    let out = match a {
        "begin" => begin(app, &tx, u, v)?,
        "mkdir" => {
            folder(&tx, u, parent)?;
            json!({"id":mkdir(app,&tx,u,parent,name,false)?})
        }
        _ => {
            let (old, dir, kind, deleted, ready) = tx
                .query_row(
                    "SELECT name,parent,kind,trash,ready FROM files WHERE uid=? AND id=? AND ready<>2",
                    params![u, id],
                    |r| {
                        Ok((
                            r.get::<_, String>(0)?,
                            r.get::<_, String>(1)?,
                            r.get::<_, String>(2)?,
                            r.get::<_, i64>(3)?,
                            r.get::<_, bool>(4)?,
                        ))
                    },
                )
                .optional()?
                .ok_or(Client("找不到项目或无权限"))?;
            ensure!(
                ready == (a != "cancel") && (deleted > 0) == matches!(a, "restore" | "purge"),
                Client("文件状态已变化，请刷新")
            );
            let original = matches!(a, "trash" | "restore" | "rename" | "move")
                .then(|| native::location(&tx, id))
                .transpose()?;
            match a {
                "star" => {
                    tx.execute("UPDATE files SET starred=1-starred WHERE id=?", [id])?;
                }
                "share" => {
                    ensure!(kind != "folder", Client("只能分享文件"));
                    tx.execute("UPDATE files SET shared=1-shared WHERE id=?", [id])?;
                }
                "trash" => {
                    ensure!(
                        !tx.has(
                            "SELECT 1 FROM files WHERE parent=? AND trash=0 AND ready<>2",
                            [id]
                        )?,
                        Client("请先移出目录内的文件或取消未完成上传")
                    );
                    tx.execute(
                        "UPDATE files SET trash=?,shared=0 WHERE id=?",
                        params![now(), id],
                    )?;
                }
                "purge" | "cancel" => {
                    tx.execute("INSERT INTO garbage VALUES(?)", [id])?;
                    tx.execute("DELETE FROM files WHERE id=?", [id])?;
                }
                "restore" | "rename" | "move" => {
                    let dest = match a {
                        "move" => parent,
                        "restore" if folder(&tx, u, &dir).is_err() => "",
                        _ => &dir,
                    };
                    folder(&tx, u, dest)?;
                    if kind == "folder" && a == "move" {
                        ensure!(!tx.has("WITH RECURSIVE parents(id) AS (SELECT ? UNION SELECT parent FROM files JOIN parents ON files.id=parents.id) SELECT 1 FROM parents WHERE id=?",params![dest,id])?,Client("不能移到自身或子目录"));
                    }
                    let n = if a == "rename" {
                        valid(name)?;
                        name
                    } else {
                        &old
                    };
                    let n = unique(&tx, u, dest, n, id)?;
                    tx.execute(
                        "UPDATE files SET name=?,parent=?,kind=?,trash=0 WHERE id=?",
                        params![
                            n,
                            dest,
                            if matches!(kind.as_str(), "folder" | "sealed") {
                                &kind
                            } else {
                                media::format(&n).0
                            },
                            id
                        ],
                    )?;
                }
                _ => bail!(Client("操作无效")),
            }
            if let Some(old) = original {
                moves.plan(app, &tx, id, old)?;
            }
            json!({})
        }
    };
    moves.commit(app, tx)?;
    if matches!(a, "purge" | "cancel") {
        clean(app, c)?
    }
    Ok(out)
}
