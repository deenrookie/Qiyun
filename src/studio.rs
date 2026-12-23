use super::*;
use exif::{Exif, In, Tag};
use std::io::Read;

fn coords(e: &Exif, tag: Tag, side: Tag) -> Option<f64> {
    let exif::Value::Rational(r) = &e.get_field(tag, In::PRIMARY)?.value else {
        return None;
    };
    if r.len() != 3 {
        return None;
    }
    let val = r[0].to_f64() + r[1].to_f64() / 60. + r[2].to_f64() / 3600.;
    let sign = match e
        .get_field(side, In::PRIMARY)?
        .display_value()
        .to_string()
        .trim_matches('"')
    {
        "S" | "W" => -1.,
        "N" | "E" => 1.,
        _ => return None,
    };
    val.is_finite().then_some(val * sign)
}
pub(crate) fn meta(path: &std::path::Path) -> Value {
    // Omit the marker so a later full deployment can complete the index.
    let mut m = if router_mode() {
        json!({})
    } else {
        json!({"motion":false})
    };
    if let Ok(reader) = image::ImageReader::open(path).and_then(|r| r.with_guessed_format())
        && let Ok((w, h)) = reader.into_dimensions()
    {
        m["width"] = json!(w);
        m["height"] = json!(h);
    }
    let Ok(f) = fs::File::open(path) else {
        return m;
    };
    let mut buf = Vec::new();
    if f.take(if router_mode() { 262144 } else { 2097152 })
        .read_to_end(&mut buf)
        .is_err()
    {
        return m;
    }
    if !router_mode()
        && buf.starts_with(&[0xff, 0xd8])
        && (buf.windows(11).any(|s| s == b"MotionPhoto")
            || buf.windows(10).any(|s| s == b"MicroVideo"))
        && derivative::motion_offset(path).is_some()
    {
        m["motion"] = json!(true);
    }
    let Ok(e) = exif::Reader::new()
        .continue_on_error(true)
        .read_from_container(&mut std::io::Cursor::new(buf))
        .or_else(|e| e.distill_partial_result(|_| {}))
    else {
        return m;
    };
    for (k, t) in [
        ("camera", Tag::Model),
        ("lens", Tag::LensModel),
        ("time", Tag::DateTimeOriginal),
        ("iso", Tag::PhotographicSensitivity),
        ("f", Tag::FNumber),
        ("exposure", Tag::ExposureTime),
        ("focal", Tag::FocalLength),
    ] {
        if let Some(v) = e.get_field(t, In::PRIMARY) {
            m[k] = json!(
                v.display_value()
                    .to_string()
                    .trim_matches('"')
                    .chars()
                    .take(100)
                    .collect::<String>()
            );
        }
    }
    if let (Some(lat), Some(lon)) = (
        coords(&e, Tag::GPSLatitude, Tag::GPSLatitudeRef),
        coords(&e, Tag::GPSLongitude, Tag::GPSLongitudeRef),
    ) && lat.abs() <= 90.
        && lon.abs() <= 180.
    {
        m["lat"] = json!(lat);
        m["lon"] = json!(lon);
    }
    m
}
pub fn index(app: &App, c: &Connection, id: &str) -> Result<()> {
    let m = meta(&app.blob(c, id)?);
    save_meta(c, id, &m)
}
pub(crate) fn save_meta(c: &Connection, id: &str, m: &Value) -> Result<()> {
    let date = strval(m, "time").to_owned();
    c.execute("INSERT INTO details(file,meta,shot) SELECT id,?1,unixepoch(?2,'utc') FROM files WHERE id=?3 ON CONFLICT(file) DO UPDATE SET meta=excluded.meta,shot=coalesce(excluded.shot,details.shot)",params![m.to_string(),date,id])?;
    Ok(())
}
pub fn backfill(app: App) -> Result<()> {
    let c = app.db()?;
    loop {
        let ids=c.prepare("SELECT id FROM files WHERE ready=1 AND trash=0 AND kind='image' AND id NOT IN (SELECT file FROM batch_index) AND id NOT IN (SELECT file FROM details WHERE meta<>'' AND json_extract(nullif(meta,''),'$.motion') IS NOT NULL) LIMIT 20")?.query_map([],|r|r.get::<_,String>(0))?.collect::<rusqlite::Result<Vec<_>>>()?;
        if ids.is_empty() {
            break;
        }
        for id in ids {
            index(&app, &c, &id)?;
            std::thread::sleep(std::time::Duration::from_millis(20));
        }
    }
    Ok(())
}
pub fn event(c: &Connection, u: i64, a: &str) {
    let _ = c.execute(
        "INSERT INTO events(at,actor,action) VALUES(?,?,?)",
        params![now(), u, a],
    );
}
pub fn items(c: &Connection, sql: &str, args: impl rusqlite::Params) -> Result<Vec<Value>> {
    use rusqlite::types::ValueRef;
    let mut q = c.prepare(sql)?;
    let cols = q
        .column_names()
        .iter()
        .map(|s| s.to_string())
        .collect::<Vec<_>>();
    Ok(q.query_map(args, |r| {
        let mut v = json!({});
        for (i, k) in cols.iter().enumerate() {
            v[k] = match r.get_ref(i)? {
                ValueRef::Integer(i) => json!(i),
                ValueRef::Real(f) => json!(f),
                ValueRef::Text(s) => json!(String::from_utf8_lossy(s)),
                _ => Value::Null,
            }
        }
        Ok(v)
    })?
    .collect::<rusqlite::Result<Vec<_>>>()?)
}
pub fn handle(app: &App, c: &mut Connection, u: i64, v: &Value) -> Result<Value> {
    let a = strval(v, "action");
    let id = strval(v, "id");
    let title = strval(v, "name").trim();
    let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    let mut moves = native::Moves::default();
    let mut out = json!({});
    match a {
        "newAlbum" | "renameAlbum" => {
            ensure!(
                !title.is_empty() && title.chars().count() <= 80,
                Client("相册名称限 1 至 80 个字符")
            );
            let key = if a == "newAlbum" {
                random()
            } else {
                id.to_string()
            };
            let changed = if a == "newAlbum" {
                tx.execute(
                    "INSERT OR IGNORE INTO albums VALUES(?,?,?)",
                    params![key, u, title],
                )?
            } else {
                tx.execute(
                    "UPDATE OR IGNORE albums SET title=? WHERE id=? AND owner=?",
                    params![title, id, u],
                )?
            };
            ensure!(changed == 1, Client("相册不存在或名称重复"));
            out = json!({"id":key});
        }
        "deleteAlbum" => {
            ensure!(
                tx.execute("DELETE FROM albums WHERE id=? AND owner=?", params![id, u])? == 1,
                Client("相册不存在")
            );
        }
        "collect" | "uncollect" | "annotate" | "favorite" | "discardSimilar" | "discard"
        | "publish" => {
            let ids = v["ids"].as_array().ok_or(Client("未选择文件"))?;
            ensure!(
                !ids.is_empty() && ids.len() <= 200,
                Client("请选择 1 至 200 个文件")
            );
            if a == "discardSimilar" {
                curation::guard(&tx, u, id, ids)?;
            }
            let managing = matches!(a, "collect" | "uncollect")
                && tx.has(
                    "SELECT 1 FROM albums WHERE owner=? AND id=?",
                    params![u, id],
                )?;
            if matches!(a, "collect" | "uncollect") && !managing {
                ensure!(tx.has("SELECT 1 FROM album_roles WHERE album=? AND uid=? AND (role='editor' OR ?)",params![id,u,a=="uncollect"] )?,Client("没有该相册的投稿权限"));
            }
            let yes = v["on"].as_bool().unwrap_or(true);
            for entry in ids {
                let key = entry.as_str().unwrap_or_default();
                if a == "uncollect" && managing {
                    tx.execute(
                        "DELETE FROM members WHERE album=? AND file=?",
                        params![id, key],
                    )?;
                    continue;
                }
                ensure!(tx.has("SELECT 1 FROM files WHERE uid=? AND id=? AND ready=1 AND trash=0 AND kind<>'folder' AND (? OR kind IN ('image','video'))",params![u,key,a!="collect"||managing])?,Client("文件已变化或无权修改"));
                match a {
                    "collect" => tx.execute(
                        "INSERT OR IGNORE INTO members VALUES(?,?)",
                        params![id, key],
                    )?,
                    "uncollect" => tx.execute(
                        "DELETE FROM members WHERE album=? AND file=?",
                        params![id, key],
                    )?,
                    "annotate" => {
                        ensure!(
                            title.chars().count() <= 300,
                            Client("标签和备注最多 300 个字符")
                        );
                        tx.execute("INSERT INTO details(file,note,meta) VALUES(?,?,'') ON CONFLICT(file) DO UPDATE SET note=excluded.note",params![key,title])?
                    }
                    "favorite" => {
                        tx.execute("UPDATE files SET starred=? WHERE id=?", params![yes, key])?
                    }
                    "publish" => {
                        tx.execute("UPDATE files SET shared=? WHERE id=?", params![yes, key])?
                    }
                    _ => {
                        let old = native::location(&tx, key)?;
                        let n = tx.execute(
                            "UPDATE files SET shared=0,trash=? WHERE id=?",
                            params![now(), key],
                        )?;
                        moves.plan(app, &tx, key, old)?;
                        n
                    }
                };
            }
        }
        "makeLink" => {
            ensure!(tx.has("SELECT 1 FROM files WHERE uid=? AND id=? AND ready=1 AND trash=0 AND kind='sealed'",params![u,id])?,Client("仅支持密封包"));
            let hours = v["hours"].as_i64().unwrap_or(24);
            ensure!([1, 24, 168].contains(&hours), Client("期限无效"));
            let token = random();
            let expires = now() + hours * 3600;
            tx.execute(
                "INSERT INTO tickets(id,file,secret,expires,burn) VALUES(?,?,?,?,?)",
                params![
                    random(),
                    id,
                    digest(&token),
                    expires,
                    v["burn"].as_bool().unwrap_or(false)
                ],
            )?;
            out = json!({"token":token,"expires":expires});
        }
        "unlink" => {
            ensure!(
                tx.execute(
                    "DELETE FROM tickets WHERE id=? AND file IN(SELECT id FROM files WHERE uid=?)",
                    params![id, u]
                )? == 1,
                Client("链接已失效")
            );
        }
        _ => bail!(Client("未知操作")),
    }
    moves.commit(app, tx)?;
    Ok(out)
}
pub fn summary(c: &Connection, u: i64) -> Result<Value> {
    let albums = items(
        c,
        "SELECT a.id,title name,count(f.id) total,creator.name creator,CASE WHEN a.owner=?1 THEN 'owner' ELSE ar.role END role,(SELECT count(*) FROM album_roles WHERE album=a.id) people, (SELECT f2.id FROM members m2 JOIN files f2 ON m2.file=f2.id WHERE m2.album=a.id AND f2.trash=0 AND f2.ready=1 AND f2.kind='image' ORDER BY f2.created DESC LIMIT 1) cover FROM albums a JOIN users creator ON creator.id=a.owner LEFT JOIN album_roles ar ON ar.album=a.id AND ar.uid=?1 LEFT JOIN members m ON m.album=a.id LEFT JOIN files f ON f.id=m.file AND f.trash=0 AND f.ready=1 AND (a.owner=?1 OR f.kind IN ('image','video')) WHERE a.owner=?1 OR ar.uid=?1 GROUP BY a.id ORDER BY a.rowid DESC",
        [u],
    )?;
    let stats = items(
        c,
        "SELECT kind,count(*) total,sum(size) bytes FROM files WHERE uid=? AND ready=1 AND trash=0 GROUP BY kind",
        [u],
    )?;
    let links = items(
        c,
        "SELECT t.id,t.file,t.expires,t.hits,t.burn,f.size,f.name FROM tickets t JOIN files f ON f.id=t.file WHERE f.uid=? AND t.expires>? ORDER BY t.rowid DESC",
        params![u, now()],
    )?;
    let backup: Option<i64> = c.query_row(
        "SELECT max(created) FROM files WHERE uid=? AND source<>'' AND ready=1",
        [u],
        |r| r.get(0),
    )?;
    Ok(json!({"albums":albums,"stats":stats,"links":links,"backup":backup}))
}
pub async fn redeem(State(app): State<App>, h: HeaderMap, Json(v): Json<Value>) -> Response {
    if !h.contains_key("x-qiyun") {
        return StatusCode::FORBIDDEN.into_response();
    }
    let result=tokio::task::spawn_blocking(move||->Result<fs::File>{
 let mut c=app.db()?;
 let tx=c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
 let (id,file,owner,burn):(String,String,i64,bool)=tx.query_row("SELECT t.id,t.file,f.uid,t.burn FROM tickets t JOIN files f ON f.id=t.file WHERE t.secret=? AND t.expires>? AND f.kind='sealed' AND f.trash=0",params![digest(strval(&v,"token")),now()],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?,r.get(3)?))).optional()?.ok_or(Client("链接已失效、已使用或已撤销"))?;
 let stream=fs::File::open(app.blob(&tx,&file)?)?;
 tx.execute(if burn{"DELETE FROM tickets WHERE id=?"}else{"UPDATE tickets SET hits=hits+1 WHERE id=?"},[id])?;
 tx.commit()?;event(&c,owner,"redeem");Ok(stream)
 }).await.map_err(anyhow::Error::from).and_then(|r|r);
    match result {
        Err(e) => error(e),
        Ok(stream) => {
            let stream = tokio_util::io::ReaderStream::new(tokio::fs::File::from_std(stream));
            (
                [("content-type", "application/octet-stream")],
                axum::body::Body::from_stream(stream),
            )
                .into_response()
        }
    }
}
