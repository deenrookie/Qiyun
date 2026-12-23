mod adaptive;
mod covers;
mod batch;
mod curation;
mod derivative;
mod editor;
mod family;
mod library;
mod media;
mod migrate;
mod native;
mod ops;
mod pair;
mod scan;
mod storage;
mod stories;
mod studio;
mod vision;

use anyhow::{Result, bail, ensure};
use argon2::{Argon2, PasswordHash, PasswordHasher, PasswordVerifier, password_hash::SaltString};
use axum::{
    Json, Router,
    body::Bytes,
    extract::{DefaultBodyLimit, Path, Query, State},
    http::{HeaderMap, StatusCode},
    response::{Html, IntoResponse, Response},
    routing::{get, post, put},
};
use rand::{RngCore, rngs::OsRng};
use rusqlite::{Connection, OptionalExtension, params};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    env, fs,
    path::PathBuf,
    sync::Arc,
    time::{SystemTime, UNIX_EPOCH},
};
use tokio::sync::Semaphore;

static ROUTER_MODE: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
fn router_mode() -> bool {
    *ROUTER_MODE.get_or_init(|| false)
}
fn profile() -> &'static str {
    if router_mode() { "router" } else { "full" }
}

#[derive(Clone)]
struct App {
    root: PathBuf,
    pools: Arc<ops::Pools>,
    passwords: Arc<Semaphore>,
    images: Arc<Semaphore>,
    covers: Arc<covers::Cache>,
    transfers: Arc<Semaphore>,
    storage: Arc<storage::Storage>,
}
fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64
}
fn random() -> String {
    let mut b = [0u8; 32];
    OsRng.fill_bytes(&mut b);
    format!("{:x}", Sha256::digest(b))
}
fn digest(s: &str) -> String {
    format!("{:x}", Sha256::digest(s.as_bytes()))
}
fn strval<'a>(v: &'a Value, k: &str) -> &'a str {
    v[k].as_str().unwrap_or_default()
}
#[derive(Debug, thiserror::Error)]
#[error("{0}")]
struct Client(&'static str);
fn error(e: anyhow::Error) -> Response {
    let (code, msg) = if let Some(Client(m)) = e.downcast_ref::<Client>() {
        (
            if *m == "请重新登录" {
                StatusCode::UNAUTHORIZED
            } else {
                StatusCode::BAD_REQUEST
            },
            *m,
        )
    } else {
        eprintln!("{e:#}");
        (
            StatusCode::INTERNAL_SERVER_ERROR,
            "操作失败，请检查磁盘和服务日志",
        )
    };
    (code, Json(json!({"error":msg}))).into_response()
}
fn hashed(pass: &str) -> Result<String> {
    ensure!(
        pass.chars().count() >= 10 && pass.len() <= 256,
        Client("密码至少 10 个字符，最多 256 字节")
    );
    Argon2::default()
        .hash_password(pass.as_bytes(), &SaltString::generate(&mut OsRng))
        .map(|v| v.to_string())
        .map_err(|_| anyhow::anyhow!("密码处理失败"))
}
fn valid_user_name(name: &str) -> Result<()> {
    native::valid(name)?;
    ensure!(
        !name.is_empty()
            && name.chars().count() <= 32
            && name
                .chars()
                .all(|ch| ch.is_alphanumeric() || "-_".contains(ch)),
        Client("账号限 1–32 个汉字、字母、数字、减号或下划线")
    );
    Ok(())
}
fn add_user(c: &Connection, name: &str, pass: &str, admin: bool) -> Result<()> {
    valid_user_name(name)?;
    ensure!(
        c.execute(
            "INSERT OR IGNORE INTO users(name,password,admin) VALUES(?,?,?)",
            params![name, hashed(pass)?, admin]
        )? == 1,
        Client("账号已存在")
    );
    Ok(())
}
struct User {
    id: i64,
    name: String,
    admin: bool,
    sid: i64,
}
fn auth(c: &Connection, h: &HeaderMap) -> Result<User> {
    let token = h
        .get("authorization")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .or_else(|| {
            h.get("cookie")?
                .to_str()
                .ok()?
                .split(';')
                .find_map(|s| s.trim().strip_prefix("qy="))
        })
        .unwrap_or_default();
    c.query_row("SELECT u.id,u.name,u.admin,s.id FROM sessions s JOIN users u ON u.id=s.uid WHERE digest=? AND until>?",params![digest(token),now()],|r|Ok(User{id:r.get(0)?,name:r.get(1)?,admin:r.get(2)?,sid:r.get(3)?})).optional()?.ok_or_else(||Client("请重新登录").into())
}
fn check_pass(c: &Connection, name: &str, pass: &str) -> Result<(i64, String)> {
    let row = c
        .query_row("SELECT id,password FROM users WHERE name=?", [name], |r| {
            Ok((r.get::<_, i64>(0)?, r.get::<_, String>(1)?))
        })
        .optional()?;
    let Some((uid, encoded)) = row else {
        let _ = hashed("dummy-unavailable");
        bail!(Client("账号或密码不正确"))
    };
    ensure!(
        PasswordHash::new(&encoded).is_ok_and(|p| Argon2::default()
            .verify_password(pass.as_bytes(), &p)
            .is_ok()),
        Client("账号或密码不正确")
    );
    Ok((uid, encoded))
}
fn new_session(c: &Connection, uid: i64, device: &str) -> Result<(String, i64, i64)> {
    let ttl = if device.is_empty() {
        30 * 86400
    } else {
        180 * 86400
    };
    let label = if device.is_empty() {
        "浏览器".to_owned()
    } else {
        device.chars().take(48).collect::<String>()
    };
    let key = random();
    c.execute("DELETE FROM sessions WHERE until<=?", [now()])?;
    c.execute(
        "INSERT INTO sessions(uid,digest,device,until) VALUES(?,?,?,?)",
        params![uid, digest(&key), label, now() + ttl],
    )?;
    let sid = c.last_insert_rowid();
    c.execute(
        "INSERT OR REPLACE INTO seen VALUES(?,?)",
        params![sid, now()],
    )?;
    Ok((key, ttl, sid))
}
fn api_sync(app: App, h: HeaderMap, v: Value) -> Result<Response> {
    let mut c = app.db()?;
    let action = strval(&v, "action");
    let name = strval(&v, "name").trim();
    let pass = strval(&v, "password");
    if action == "pairLogin" {
        return Ok(Json(pair::redeem(&app, &mut c, &v)?).into_response());
    }
    if action == "login" {
        let (uid, old) = check_pass(&c, name, pass)?;
        let device = strval(&v, "device");
        let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
        ensure!(
            tx.has(
                "SELECT 1 FROM users WHERE id=? AND password=?",
                params![uid, old]
            )?,
            Client("请重新登录")
        );
        let (key, ttl, _) = new_session(&tx, uid, device)?;
        studio::event(&tx, uid, "login");
        let setup = device.is_empty()
            && tx.execute(
                "DELETE FROM config WHERE key='first-web-pair' AND value=?",
                [uid.to_string()],
            )? > 0;
        tx.commit()?;
        if !device.is_empty() {
            return Ok(Json(json!({"token":key})).into_response());
        }
        let secure = if env::var("QIYUN_SECURE").as_deref() == Ok("1") {
            "; Secure"
        } else {
            ""
        };
        return Ok((
            [(
                "set-cookie",
                format!("qy={key}; Path=/; HttpOnly; SameSite=Strict; Max-Age={ttl}{secure}"),
            )],
            Json(json!({"ok":true,"setup":setup})),
        )
            .into_response());
    }
    let user = auth(&c, &h)?;
    let u = user.id;
    // Avoid a writer reservation on every read, even for zero-row updates.
    let seen = now();
    if c.has(
        "SELECT 1 FROM seen WHERE sid=? AND last<?",
        params![user.sid, seen - 60],
    )? {
        // A stale activity timestamp can wait for the next request.
        c.busy_timeout(std::time::Duration::ZERO)?;
        let _ = c.execute(
            "UPDATE seen SET last=? WHERE sid=? AND last<?",
            params![seen, user.sid, seen - 60],
        );
        c.busy_timeout(std::time::Duration::from_secs(15))?;
    }
    if router_mode() {
        let heavy = matches!(
            action,
            "visionStart"
                | "personName"
                | "personMerge"
                | "prepareMedia"
                | "editPhoto"
                | "curation"
                | "discardSimilar"
        ) || (action == "list"
            && matches!(
                strval(&v, "mode"),
                "semantic" | "story" | "person" | "ocr" | "category" | "best"
            ));
        ensure!(!heavy, Client("路由器轻量模式未开启此功能"));
    }
    let out = match action {
        "stories" if router_mode() => json!({"stories":[]}),
        "pairCreate" => pair::create(&mut c, &h, &v)?,
        "pairStatus" => pair::status(&c, &user, v["id"].as_i64().unwrap_or(0))?,
        "pairPending" => json!(pair::pending(&c, &user)?),
        "pairCancel" => {
            c.execute(
                "DELETE FROM pairings WHERE id=? AND (issuer=? OR ?)",
                params![v["id"].as_i64(), u, user.admin],
            )?;
            json!({})
        }
        "rescan" => {
            ensure!(user.admin, Client("需要管理员权限"));
            scan::run(&app, &mut c)?
        }
        "albumInfo" | "albumRole" | "leaveAlbum" | "albumNote" | "removeAlbumNote"
        | "albumLink" | "revokeAlbumLink" => family::manage(&mut c, u, &v)?,
        "visionStatus" | "visionStart" | "visionClear" | "personName" | "personMerge" => {
            vision::api(&app, &mut c, u, &v)?
        }
        "prepareMedia" => derivative::prepare(&app, &c, u, &v)?,
        "stories" => stories::list(&c, u, &v)?,
        "editPhoto" => editor::edit(&app, &mut c, u, &v)?,
        "curation" => curation::summary(&c, u, &v)?,
        "summary" => studio::summary(&c, u)?,
        "ops" | "poolTest" | "poolDefault" | "evict" | "scrub" | "clean" | "disableLink" => {
            ops::handle(&app, &c, &user, &v)?
        }
        "collect" | "uncollect" | "newAlbum" | "renameAlbum" | "deleteAlbum" | "annotate"
        | "favorite" | "discardSimilar" | "discard" | "publish" | "makeLink" | "unlink" => {
            studio::handle(&app, &mut c, u, &v)?
        }
        "backupIndex" => batch::index_page(&c, u, &v)?,
        "me" => {
            let used: i64 = c.query_row(
                "SELECT coalesce(sum(size),0) FROM files WHERE uid=? AND ready=1",
                [u],
                |r| r.get(0),
            )?;
            json!({"batchV1":true,"batchLiveV1":true,"profile":profile(),"media":derivative::capabilities(),"thumbnails":adaptive::policy().capabilities(),"name":user.name,"admin":user.admin,"used":used,"free":fs2::available_space(&app.root)?,"total":fs2::total_space(&app.root)?})
        }
        "createUser" => {
            ensure!(user.admin, Client("仅管理员可以添加成员"));
            let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
            add_user(&tx, name, pass, false)?;
            native::account(&app, name)?;
            tx.commit()?;
            json!({})
        }
        "password" => {
            let (_, old) = check_pass(&c, &user.name, strval(&v, "old"))?;
            let hash = hashed(pass)?;
            let tx = c.transaction()?;
            ensure!(
                tx.execute(
                    "UPDATE users SET password=? WHERE id=? AND password=?",
                    params![hash, u, old]
                )? == 1,
                Client("请重新登录")
            );
            tx.execute(
                "DELETE FROM sessions WHERE uid=? AND id<>?",
                params![u, user.sid],
            )?;
            tx.execute(
                "DELETE FROM pairings WHERE target=? OR issuer=?",
                params![u, u],
            )?;
            tx.commit()?;
            json!({})
        }
        "sessions" => {
            let mut q = c.prepare(
                "SELECT id,device,until FROM sessions WHERE uid=? AND until>? ORDER BY id DESC",
            )?;
            let rows=q.query_map(params![u,now()],|r|Ok(json!({"id":r.get::<_,i64>(0)?,"name":r.get::<_,String>(1)?,"until":r.get::<_,i64>(2)?,"current":r.get::<_,i64>(0)?==user.sid})))?.collect::<rusqlite::Result<Vec<_>>>()?;
            json!(rows)
        }
        "revoke" => {
            c.execute(
                "DELETE FROM sessions WHERE uid=? AND id=?",
                params![u, v["session"].as_i64()],
            )?;
            json!({})
        }
        "logout" => {
            c.execute("DELETE FROM sessions WHERE id=?", [user.sid])?;
            studio::event(&c, u, "logout");
            return Ok((
                [(
                    "set-cookie",
                    "qy=; Max-Age=0; Path=/; HttpOnly; SameSite=Strict",
                )],
                Json(json!({})),
            )
                .into_response());
        }
        _ => library::dispatch(&app, &mut c, u, &v)?,
    };
    if !matches!(
        action,
        "ops"
            | "albumInfo"
            | "stories"
            | "curation"
            | "visionStatus"
            | "prepareMedia"
            | "calendar"
            | "verifiedCopies"
            | "backupIndex"
            | "pairStatus"
            | "pairPending"
            | "me"
            | "list"
            | "pending"
            | "sessions"
            | "summary"
            | "status"
            | "begin"
            | "finish"
    ) {
        studio::event(&c, u, action)
    }
    Ok(Json(out).into_response())
}
async fn api(State(app): State<App>, h: HeaderMap, Json(v): Json<Value>) -> Response {
    if !h.contains_key("x-qiyun") {
        return StatusCode::FORBIDDEN.into_response();
    }
    let upload = matches!(strval(&v, "action"), "begin" | "finish" | "cancel");
    let pool = if upload {
        &app.storage.requests
    } else if matches!(
        strval(&v, "action"),
        "login" | "pairLogin" | "password" | "createUser"
    ) {
        &app.passwords
    } else {
        &app.transfers
    };
    let Ok(permit) = pool.clone().try_acquire_owned() else {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({"error":"服务繁忙，请稍后重试"})),
        )
            .into_response();
    };
    let disk = if upload {
        Some(app.storage.write().await)
    } else {
        None
    };
    tokio::task::spawn_blocking(move || {
        let _guard = (permit, disk);
        api_sync(app, h, v).unwrap_or_else(error)
    })
    .await
    .unwrap_or_else(|e| error(e.into()))
}
fn english_console() -> bool {
    static ENGLISH: std::sync::LazyLock<bool> = std::sync::LazyLock::new(|| {
        env::var("QIYUN_LANG").is_ok_and(|v| v.eq_ignore_ascii_case("en") || v.starts_with("en-"))
    });
    *ENGLISH
}
fn main() -> Result<()> {
    launch().map_err(|e| {
        if !english_console() {
            return e;
        }
        // Only translate known diagnostics on startup failure. Never rewrite paths or file names.
        let catalog: Value =
            serde_json::from_str(include_str!("../web/en.json")).unwrap_or_default();
        let text = e
            .chain()
            .map(|cause| {
                let message = cause.to_string();
                catalog[&message].as_str().unwrap_or(&message).to_owned()
            })
            .collect::<Vec<_>>()
            .join(": ");
        anyhow::anyhow!(text)
    })
}
fn launch() -> Result<()> {
    // SQLite's Unix VFS needs a writable fallback even in scratch containers.
    // SAFETY: this is the only call from main, before starting any threads,
    // building Tokio or opening a SQLite connection.
    #[cfg(unix)]
    if env::var_os("SQLITE_TMPDIR").is_none_or(|v| v.is_empty()) {
        let data = std::path::absolute(env::var_os("QIYUN_DATA").unwrap_or_else(|| "data".into()))?;
        unsafe { env::set_var("SQLITE_TMPDIR", data.join(".qiyun/tmp")) };
    }
    let lite = adaptive::init()?;
    ROUTER_MODE.set(lite).unwrap();
    let mut runtime = tokio::runtime::Builder::new_multi_thread();
    if lite {
        runtime.worker_threads(1).max_blocking_threads(4);
        if crate::english_console() {
            eprintln!("Qiyun · Router mode");
        } else {
            eprintln!("栖云 · 路由器轻量模式");
        }
    }
    runtime.enable_all().build()?.block_on(run_server())
}
async fn run_server() -> Result<()> {
    let base = std::path::absolute(env::var_os("QIYUN_DATA").unwrap_or_else(|| "data".into()))?;
    let args: Vec<_> = env::args().skip(1).collect();
    let mode = match args.as_slice() {
        [] => "",
        [flag] if matches!(flag.as_str(), "--verify" | "--rescan" | "--rebuild") => flag.as_str(),
        [flag, dest] if flag == "--migrate-to" => return migrate::run(&base, &PathBuf::from(dest)),
        _ => bail!("用法 qiyun [--verify | --rescan | --rebuild | --migrate-to 新目录]"),
    };
    ensure!(
        !base.join("index.db").try_exists()?,
        "发现旧库，请停服并运行 qiyun --migrate-to 新目录绝对路径"
    );
    let meta = base.join(".qiyun");
    let exists = meta.join("index.db").is_file();
    let rebuild = mode == "--rebuild";
    ensure!(
        !meta.join("incomplete").try_exists()?,
        "迁移尚未完成，禁止使用此目录"
    );
    if rebuild {
        ensure!(!exists && base.is_dir(), "重建只适用于没有索引的现有目录");
        for file in ["index.db-wal", "index.db-shm", "index.db-journal"] {
            ensure!(
                !meta.join(file).try_exists()?,
                "检测到数据库残留，请先完整备份并恢复数据库"
            );
        }
    } else if !exists {
        ensure!(mode.is_empty(), "未找到数据目录中的 .qiyun/index.db");
        fs::create_dir_all(&base)?;
        ensure!(
            fs::read_dir(&base)?.next().is_none(),
            "数据目录非空且无索引，请恢复备份或使用 --rebuild"
        );
    }
    let (state, _locks) = native::open(&base)?;
    #[cfg(unix)]
    native::sqlite_temp(&state.root)?;
    ensure!(!state.root.join("incomplete").try_exists()?, "未完成的迁移");
    if !exists {
        ensure!(
            !state.root.join("index.db").try_exists()?
                && fs::read_dir(state.root.join("journal"))?.next().is_none(),
            "索引状态已改变，请检查备份"
        );
    }
    let mut c = state.db()?;
    c.execute_batch(include_str!("schema.sql"))?;
    native::recover(&state, &c)?;
    batch::recover(&state)?;
    if mode.is_empty() && !c.has("SELECT 1 FROM config WHERE key='formats38'", [])? {
        let tx = c.transaction()?;
        let files = studio::items(
            &tx,
            "SELECT id,name FROM files WHERE kind='doc' AND ready=1",
            [],
        )?;
        for file in files {
            let kind = media::format(strval(&file, "name")).0;
            if kind != "doc" {
                tx.execute(
                    "UPDATE files SET kind=? WHERE id=?",
                    params![kind, strval(&file, "id")],
                )?;
            }
        }
        tx.execute("INSERT OR IGNORE INTO config VALUES('formats38','1')", [])?;
        tx.commit()?;
    }
    for row in studio::items(&c, "SELECT DISTINCT pool FROM locations", [])? {
        state.pool(strval(&row, "pool"))?;
    }
    state.pool(&state.current(&c)?)?;
    if mode == "--verify" {
        return library::verify(&state, &c);
    }
    let first_setup = !c.has("SELECT 1 FROM users", [])?;
    if first_setup {
        ensure!(mode != "--rescan", "缺少账号");
        let name = env::var("QIYUN_ADMIN").unwrap_or_else(|_| "admin".into());
        if crate::english_console() {
            println!("First setup · Administrator {name}");
        } else {
            println!("首次设置 · 管理员 {name}");
        }
        let pass = match env::var("QIYUN_PASSWORD") {
            Ok(p) => p,
            Err(_) => rpassword::prompt_password(if english_console() {
                "Set password (min 10 characters, input hidden): "
            } else {
                "设置密码（至少 10 个字符，输入不显示）: "
            })?,
        };
        let tx = c.transaction()?;
        add_user(&tx, &name, &pass, true)?;
        if !rebuild {
            tx.execute(
                "INSERT OR REPLACE INTO config(key,value) VALUES('first-web-pair',?)",
                [tx.last_insert_rowid().to_string()],
            )?;
        }
        native::account(&state, &name)?;
        tx.commit()?;
    }
    if rebuild || mode == "--rescan" {
        println!("{}", scan::run(&state, &mut c)?);
        return library::verify(&state, &c);
    }
    // Only initialize newly configured pools. Never recreate a missing account on a known pool.
    for (pool, dir) in state.pools.iter().filter(|(k, _)| k.as_str() != "local") {
        let key = format!("pool-init:{pool}");
        if !c.has("SELECT 1 FROM config WHERE key=?", [&key])? {
            if !c.has("SELECT 1 FROM locations WHERE pool=?", [pool])? {
                for user in studio::items(&c, "SELECT name FROM users", [])? {
                    let name = strval(&user, "name");
                    native::valid(name)?;
                    native::checked(dir, std::path::Path::new(name), true)?;
                }
            }
            c.execute("INSERT INTO config VALUES(?,'1')", [key])?;
        }
    }
    library::clean(&state, &c)?;
    c.execute(
        "DELETE FROM pairings WHERE expires<=? OR sid IS NULL",
        [now()],
    )?;
    c.execute("INSERT OR IGNORE INTO seen SELECT id,0 FROM sessions", [])?;
    if !router_mode() {
        let worker = state.clone();
        std::thread::spawn(move || {
            if let Err(e) = studio::backfill(worker) {
                eprintln!("EXIF: {e}")
            }
        });
    }
    let addr = env::var("QIYUN_BIND").unwrap_or_else(|_| "127.0.0.1:8787".into());
    let listener = tokio::net::TcpListener::bind(&addr).await?;
    if first_setup {
        pair::first(&mut c, listener.local_addr()?)?;
    }
    drop(c);
    if !router_mode() {
        vision::monitor(state.clone());
    }
    covers::worker(state.clone());
    batch::worker(state.clone());
    storage::checkpoints(state.clone());
    let app = Router::new()
        .route("/batch", put(batch::upload))
        .route(
            "/",
            get(|| async { Html(include_str!("../web/index.html")) }),
        )
        .route(
            "/style.css",
            get(|| async {
                (
                    [("content-type", "text/css")],
                    include_str!("../web/style.css"),
                )
            }),
        )
        .route(
            "/i18n.js",
            get(|| async {
                (
                    [("content-type", "text/javascript; charset=utf-8")],
                    concat!(
                        "const qEnglishText=",
                        include_str!("../web/en.json"),
                        ";\n",
                        include_str!("../web/i18n.js")
                    ),
                )
            }),
        )
        .route(
            "/en.webmanifest",
            get(|| async {
                (
                    [("content-type", "application/manifest+json")],
                    include_str!("../web/en.webmanifest"),
                )
            }),
        )
        .route(
            "/app.js",
            get(|| async {
                (
                    [("content-type", "text/javascript")],
                    concat!(
                        include_str!("../web/icons.js"),
                        "\n",
                        include_str!("../web/land.js"),
                        "\n",
                        include_str!("../web/app.js")
                    ),
                )
            }),
        )
        .route("/api", post(api).layer(DefaultBodyLimit::max(32768)))
        .route(
            "/redeem",
            post(studio::redeem).layer(DefaultBodyLimit::max(2048)),
        )
        .route(
            "/site.webmanifest",
            get(|| async {
                (
                    [("content-type", "application/manifest+json")],
                    include_str!("../web/site.webmanifest"),
                )
            }),
        )
        .route(
            "/qiyun-512.png",
            get(|| async {
                (
                    [("content-type", "image/png")],
                    include_bytes!("../brand/qiyun-512.png").as_slice(),
                )
            }),
        )
        .route(
            "/vidstack.js",
            get(|| async {
                (
                    [("content-type", "text/javascript; charset=utf-8")],
                    include_str!("../web/vidstack.js"),
                )
            }),
        )
        .route(
            "/vidstack.css",
            get(|| async {
                (
                    [("content-type", "text/css; charset=utf-8")],
                    include_str!("../web/vidstack.css"),
                )
            }),
        )
        .route(
            "/symbol.png",
            get(|| async {
                (
                    [("content-type", "image/png")],
                    include_bytes!("../web/symbol.png").as_slice(),
                )
            }),
        )
        .route(
            "/morning.png",
            get(|| async {
                (
                    [("content-type", "image/png")],
                    include_bytes!("../web/morning.png").as_slice(),
                )
            }),
        )
        .route(
            "/qiyun.png",
            get(|| async {
                (
                    [("content-type", "image/png")],
                    include_bytes!("../web/qiyun.png").as_slice(),
                )
            }),
        )
        .route(
            "/favicon.ico",
            get(|| async {
                (
                    [("content-type", "image/x-icon")],
                    include_bytes!("../web/favicon.ico").as_slice(),
                )
            }),
        )
        .route(
            "/cover.jpg",
            get(|| async {
                (
                    [("content-type", "image/jpeg")],
                    include_bytes!("../web/cover.jpg").as_slice(),
                )
            }),
        )
        .route(
            "/fflate.js",
            get(|| async {
                (
                    [("content-type", "text/javascript")],
                    include_str!("../web/fflate.js"),
                )
            }),
        )
        .route(
            "/chunk/{id}",
            put(library::chunk).layer(DefaultBodyLimit::max(4194304)),
        )
        .route(
            "/guest/{token}",
            get(|| async { Html(include_str!("../web/visitor.html")) }),
        )
        .route(
            "/visitor.js",
            get(|| async {
                (
                    [("content-type", "text/javascript")],
                    include_str!("../web/visitor.js"),
                )
            }),
        )
        .route("/guest/{token}/index", get(family::index))
        .route("/guest/{token}/{variant}/{id}", get(family::read))
        .route("/media/{id}/{mode}", get(derivative::variant))
        .route("/file/{id}", get(media::file))
        .route("/thumb-batch", put(covers::upload))
        .route("/preview/{id}", get(covers::preview))
        .route("/thumb/{id}", get(media::thumb))
        .layer(axum::middleware::map_response(response_headers))
        .with_state(state.clone());
    if crate::english_console() {
        println!(
            "Qiyun http://{}  Data folder {}  Press Ctrl+C to stop",
            listener.local_addr()?,
            base.display()
        );
    } else {
        println!(
            "栖云已启动 http://{}  数据目录 {}  按 Ctrl+C 停止",
            listener.local_addr()?,
            base.display()
        );
    }
    axum::serve(listener, app)
        .with_graceful_shutdown(shutdown())
        .await?;
    Ok(())
}

async fn shutdown() {
    #[cfg(unix)]
    if let Ok(mut signal) =
        tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
    {
        tokio::select! {
            _=tokio::signal::ctrl_c()=>{},
            _=signal.recv()=>{},
        }
        return;
    }
    let _ = tokio::signal::ctrl_c().await;
}

trait Exists {
    fn has(&self, sql: &str, args: impl rusqlite::Params) -> rusqlite::Result<bool>;
}
impl Exists for Connection {
    fn has(&self, sql: &str, args: impl rusqlite::Params) -> rusqlite::Result<bool> {
        self.prepare(sql)?.exists(args)
    }
}

async fn response_headers(mut response: Response) -> Response {
    for (k, v) in [
        ("x-content-type-options", "nosniff"),
        ("cache-control", "private,no-store"),
        ("referrer-policy", "no-referrer"),
        (
            "content-security-policy",
            "default-src 'self'; img-src 'self' blob:; media-src 'self' blob:; style-src 'self' 'unsafe-inline'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
        ),
        ("cross-origin-resource-policy", "same-origin"),
    ] {
        response.headers_mut().insert(k, v.parse().unwrap());
    }
    response
}
