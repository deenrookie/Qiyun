use super::*;
use axum::extract::Request;
use studio::items;

fn role(c: &Connection, id: &str, u: i64) -> Result<String> {
    Ok(c.query_row("SELECT CASE WHEN owner=?2 THEN 'owner' ELSE r.role END FROM albums a LEFT JOIN album_roles r ON r.album=a.id AND r.uid=?2 WHERE a.id=?1 AND (a.owner=?2 OR r.uid=?2)", params![id,u], |r|r.get(0)).optional()?.ok_or(Client("相册不存在或未获授权"))?)
}

pub fn manage(c: &mut Connection, u: i64, v: &Value) -> Result<Value> {
    let id = strval(v, "id");
    let op = strval(v, "action");
    let tx = c.transaction_with_behavior(if op == "albumInfo" {
        rusqlite::TransactionBehavior::Deferred
    } else {
        rusqlite::TransactionBehavior::Immediate
    })?;
    let mine = role(&tx, id, u)?;
    let owner = mine == "owner";
    let mut out = json!({});
    match op {
        "albumInfo" => {
            let (title, creator): (String, String) = tx.query_row(
                "SELECT title,name FROM albums JOIN users ON users.id=owner WHERE albums.id=?",
                [id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )?;
            let people = if owner {
                items(
                    &tx,
                    "SELECT u.name,coalesce(r.role,'') role FROM users u LEFT JOIN album_roles r ON r.uid=u.id AND r.album=? WHERE u.id<>? ORDER BY u.name",
                    params![id, u],
                )?
            } else {
                vec![]
            };
            let links = if owner {
                items(
                    &tx,
                    "SELECT l.id,l.expires,count(s.file) total FROM album_links l LEFT JOIN album_snapshot s ON s.link=l.id WHERE album=? AND expires>? GROUP BY l.id ORDER BY l.rowid DESC",
                    params![id, now()],
                )?
            } else {
                vec![]
            };
            let notes = items(
                &tx,
                "SELECT n.id,n.body,u.name,n.created,(n.uid=?1 OR ?2) removable FROM album_notes n JOIN users u ON n.uid=u.id WHERE album=?3 ORDER BY n.rowid DESC LIMIT 50",
                params![u, owner, id],
            )?;
            out = json!({"owner":creator,"name":title,"role":mine,"people":people,"links":links,"notes":notes});
        }
        "albumRole" | "leaveAlbum" => {
            let (target, next) = if op == "leaveAlbum" {
                ensure!(!owner, Client("创建者不能退出相册"));
                (u, "")
            } else {
                ensure!(owner, Client("只有创建者可以调整成员"));
                let member: i64 = tx
                    .query_row(
                        "SELECT id FROM users WHERE name=? AND id<>?",
                        params![strval(v, "name"), u],
                        |r| r.get(0),
                    )
                    .optional()?
                    .ok_or(Client("请选择其他成员"))?;
                (member, v["role"].as_str().ok_or(Client("未设置权限"))?)
            };
            ensure!(matches!(next, "viewer" | "editor" | ""), Client("权限无效"));
            if next.is_empty() {
                tx.execute(
                    "DELETE FROM album_roles WHERE uid=? AND album=?",
                    params![target, id],
                )?;
                tx.execute("DELETE FROM members WHERE album=? AND file IN(SELECT id FROM files WHERE uid=?)",params![id,target])?;
                tx.execute(
                    "DELETE FROM album_notes WHERE album=? AND uid=?",
                    params![id, target],
                )?;
            } else {
                tx.execute("INSERT INTO album_roles VALUES(?,?,?) ON CONFLICT(album,uid) DO UPDATE SET role=excluded.role",params![id,target,next])?;
            }
        }
        "albumNote" => {
            ensure!(mine != "viewer", Client("只读成员无法留言"));
            let text = strval(v, "body").trim();
            ensure!(
                !text.is_empty() && text.chars().count() <= 300,
                Client("留言限 1 到 300 字")
            );
            tx.execute(
                "INSERT INTO album_notes VALUES(?,?,?,?,?)",
                params![random(), id, u, text, now()],
            )?;
        }
        "removeAlbumNote" => {
            ensure!(
                tx.execute(
                    "DELETE FROM album_notes WHERE id=? AND album=? AND (uid=? OR ?)",
                    params![strval(v, "note"), id, u, owner]
                )? == 1,
                Client("无权移除留言")
            );
        }
        "albumLink" => {
            ensure!(owner, Client("只有创建者可生成链接"));
            let hours = v["hours"].as_i64().unwrap_or(24);
            ensure!(
                matches!(hours, 1 | 24 | 168),
                Client("有效期可选 1 小时、1 天或 7 天")
            );
            let secret = random();
            let key = random();
            let expires = now() + 3600 * hours;
            tx.execute("DELETE FROM album_links WHERE expires<=?", [now()])?;
            tx.execute(
                "INSERT INTO album_links VALUES(?,?,?,?)",
                params![key, id, digest(&secret), expires],
            )?;
            let count=tx.execute("INSERT INTO album_snapshot SELECT ?1,m.file FROM members m JOIN files f ON f.id=m.file WHERE album=?2 AND f.uid=?3 AND f.ready=1 AND f.trash=0 AND kind IN ('image','video')", params![key,id,u])?;
            ensure!(count > 0, Client("请先添加自己的照片或视频"));
            out = json!({"id":key,"token":secret,"expires":expires,"total":count});
        }
        "revokeAlbumLink" => {
            ensure!(
                owner
                    && tx.execute(
                        "DELETE FROM album_links WHERE id=? AND album=?",
                        params![strval(v, "link"), id]
                    )? == 1,
                Client("链接不存在或无权撤销")
            );
        }
        _ => bail!(Client("不支持此操作")),
    }
    tx.commit()?;
    Ok(out)
}

// The public index excludes identifiers of people, comments, notes, EXIF, paths and hashes.
// Originals (including embedded metadata) require a current link and a live snapshot entry.
pub async fn index(State(app): State<App>, Path(token): Path<String>) -> Response {
    let result=tokio::task::spawn_blocking(move||->Result<Value>{
   let c=app.db()?;
   let (key,title,expires):(String,String,i64)=c.query_row("SELECT l.id,a.title,l.expires FROM album_links l JOIN albums a ON a.id=l.album WHERE secret=? AND expires>?",params![digest(&token),now()],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?))).optional()?.ok_or(Client("相册链接已过期或已撤销"))?;
   let rows=items(&c,"SELECT f.id,f.name,f.kind FROM album_snapshot s JOIN files f ON f.id=s.file WHERE s.link=? AND f.ready=1 AND f.trash=0 AND f.kind IN ('image','video') ORDER BY f.created DESC,f.rowid DESC",[key])?;
   Ok(json!({"name":title,"expires":expires,"items":rows}))
 }).await.map_err(anyhow::Error::from).and_then(|r|r);
    match result {
        Ok(out) => Json(out).into_response(),
        Err(e) => error(e),
    }
}
pub async fn read(
    State(app): State<App>,
    Path((token, variant, id)): Path<(String, String, String)>,
    req: Request,
) -> Response {
    let key = id.clone();
    let state = app.clone();
    let result=tokio::task::spawn_blocking(move||->Result<(String,PathBuf)>{
    let c=state.db()?;
    let name=c.query_row("SELECT f.name FROM album_links l JOIN album_snapshot s ON l.id=s.link JOIN files f ON f.id=s.file JOIN albums a ON a.id=l.album WHERE l.secret=? AND l.expires>? AND s.file=? AND f.ready=1 AND f.trash=0 AND f.kind IN ('image','video') AND f.uid=a.owner",params![digest(&token),now(),key],|r|r.get(0)).optional()?.ok_or(Client("链接或文件已失效"))?;
    Ok((name,state.blob(&c,&key)?))
 }).await.map_err(anyhow::Error::from).and_then(|r|r);
    let (name, path) = match result {
        Ok(f) => f,
        Err(e) => return error(e),
    };
    match variant.as_str() {
        "display" if derivative::special(&name) => {
            derivative::deliver(app, id, "display".into(), path, req).await
        }
        "file" => media::serve(name, path, req).await,
        "thumb" => covers::respond(app, id, req, true, false).await,
        _ => StatusCode::NOT_FOUND.into_response(),
    }
}
