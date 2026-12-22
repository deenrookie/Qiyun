//! Short-lived QR grants. The only durable secret is a digest, never the QR contents.
use super::*;
use qrcode::{Color, QrCode, render::unicode::Dense1x2};
use rusqlite::TransactionBehavior::Immediate;
use std::{io::IsTerminal, net::SocketAddr};

const TTL: i64 = 300;
const INVALID: Client = Client("配对码已过期、已使用或已撤销，请重新生成");

fn validate_origin(base: &str) -> Result<()> {
    let invalid = || Client("请使用栖云的局域网地址或完整 HTTPS 地址");
    let uri: axum::http::Uri = base.parse().map_err(|_| invalid())?;
    let host = uri.host().ok_or_else(invalid)?;
    let port = uri.port_u16();
    ensure!(
        base.len() <= 240
            && !base.contains(['@', '?', '#', '\\', '|', '%'])
            && !host.is_empty()
            && uri.path() == "/"
            && !base.ends_with(':')
            && (port.is_some() || uri.authority().is_some_and(|v| v.as_str() == host))
            && !matches!(host, "localhost" | "[::1]" | "[::]" | "0.0.0.0")
            && !host
                .parse::<std::net::IpAddr>()
                .is_ok_and(|ip| ip.is_loopback())
            && port != Some(0)
            && matches!(uri.scheme_str(), Some("http" | "https")),
        invalid()
    );
    if uri.scheme_str() == Some("http") {
        let lan = host
            .parse::<std::net::Ipv4Addr>()
            .is_ok_and(|ip| ip.is_private())
            || host.ends_with(".local");
        ensure!(
            lan && env::var("QIYUN_SECURE").as_deref() != Ok("1"),
            Client("远程配对请使用 HTTPS")
        );
    }
    Ok(())
}

fn issue(
    c: &Connection,
    issuer: i64,
    sid: Option<i64>,
    name: &str,
    target: Option<i64>,
    base: &str,
) -> Result<(Value, QrCode)> {
    validate_origin(base)?;
    let secret = random();
    let qr = QrCode::new(format!("QY1|{base}|{secret}"))
        .map_err(|_| Client("地址太长，无法生成配对码"))?;
    let expires = now() + TTL;
    c.execute(
        "DELETE FROM pairings WHERE expires<=? OR (issuer=? AND name=?)",
        params![now(), issuer, name],
    )?;
    ensure!(
        !c.has(
            "SELECT 1 FROM pairings WHERE issuer=? LIMIT 1 OFFSET 15",
            [issuer]
        )?,
        Client("待扫码的邀请过多，请先撤销旧邀请")
    );
    c.execute(
        "INSERT INTO pairings(digest,issuer,sid,name,target,expires) VALUES(?,?,?,?,?,?)",
        params![digest(&secret), issuer, sid, name, target, expires],
    )?;
    let out =
        json!({"id":c.last_insert_rowid(),"expires":expires,"ttl":TTL,"name":name,"server":base});
    Ok((out, qr))
}

pub fn create(c: &mut Connection, h: &HeaderMap, v: &Value) -> Result<Value> {
    let tx = c.transaction_with_behavior(Immediate)?;
    let user = auth(&tx, h)?;
    let invite = strval(v, "invite").trim();
    let (name, target) = if v.get("invite").is_some() {
        ensure!(user.admin, Client("仅管理员可以邀请家人"));
        valid_user_name(invite)?;
        let existing=tx.query_row("SELECT id,admin,EXISTS(SELECT 1 FROM managed_members WHERE uid=users.id) FROM users WHERE name=?",[invite],
            |r|Ok((r.get::<_,i64>(0)?,r.get::<_,bool>(1)?,r.get::<_,bool>(2)?))).optional()?;
        ensure!(
            existing.is_none_or(|(_, admin, managed)| !admin && managed),
            Client("已有密码账号请由本人登录后配对")
        );
        ensure!(
            existing.is_some() == (v["reuse"].as_bool() == Some(true)),
            Client("此成员已存在，请使用成员列表的配对按钮")
        );
        (invite, existing.map(|row| row.0))
    } else {
        (user.name.as_str(), Some(user.id))
    };
    let base = strval(v, "server").trim_end_matches('/');
    let (mut out, qr) = issue(&tx, user.id, Some(user.sid), name, target, base)?;
    tx.commit()?;
    // Supply modules only. The browser draws them locally and never fetches a QR URL.
    out["modules"] = Value::String(
        qr.to_colors()
            .iter()
            .map(|c| if *c == Color::Dark { '1' } else { '0' })
            .collect(),
    );
    Ok(out)
}

pub fn pending(c: &Connection, user: &User) -> Result<Vec<Value>> {
    studio::items(c,"SELECT p.id,p.name,p.expires,u.name issuer FROM pairings p JOIN users u ON u.id=p.issuer
        LEFT JOIN sessions s ON p.sid=s.id WHERE p.expires>? AND (p.sid IS NULL OR s.until>?) AND (p.issuer=? OR ?) ORDER BY p.id DESC",
        params![now(),now(),user.id,user.admin])
}

pub fn status(c: &Connection, user: &User, id: i64) -> Result<Value> {
    if let Some(device)=c.query_row(
        "SELECT s.device FROM paired_devices p JOIN sessions s ON p.sid=s.id WHERE grant_id=? AND issuer=? AND s.until>?",
        params![id,user.id,now()], |r|r.get::<_,String>(0)).optional()?{
        return Ok(json!({"state":"used","device":device}));
    }
    let valid = c.has(
        "SELECT 1 FROM pairings WHERE id=? AND issuer=? AND expires>?",
        params![id, user.id, now()],
    )?;
    Ok(json!({"state":if valid {"pending"} else {"inactive"}}))
}

pub fn redeem(app: &App, c: &mut Connection, v: &Value) -> Result<Value> {
    let code = strval(v, "code");
    let device = strval(v, "device").trim();
    ensure!(
        code.len() == 64 && code.bytes().all(|b| b.is_ascii_hexdigit()),
        INVALID
    );
    ensure!(
        !device.is_empty() && device.chars().count() <= 48 && !device.chars().any(char::is_control),
        Client("请填写有效设备名")
    );
    let tx = c.transaction_with_behavior(Immediate)?;
    let (name,target,issuer,grant):(String,Option<i64>,i64,i64)=tx.query_row(
        "DELETE FROM pairings WHERE digest=? AND expires>? AND (sid IS NULL OR EXISTS(
         SELECT 1 FROM sessions WHERE id=pairings.sid AND uid=pairings.issuer AND until>?)) RETURNING name,target,issuer,id",
        params![digest(code),now(),now()],|r| Ok((r.get(0)?,r.get(1)?,r.get(2)?,r.get(3)?))).optional()?.ok_or(INVALID)?;
    let uid = if let Some(uid) = target {
        uid
    } else {
        // Never turn a pending invitation into a grant for a newly created password account.
        add_user(&tx, &name, &random(), false)?;
        let uid = tx.last_insert_rowid();
        native::account(app, &name)?;
        tx.execute("INSERT INTO managed_members(uid) VALUES(?)", [uid])?;
        uid
    };
    let canonical: String =
        tx.query_row("SELECT name FROM users WHERE id=?", [uid], |r| r.get(0))?;
    let (key, _, sid) = new_session(&tx, uid, device)?;
    tx.execute(
        "INSERT INTO paired_devices(grant_id,issuer,sid) VALUES(?,?,?)",
        params![grant, issuer, sid],
    )?;
    studio::event(&tx, uid, "pairLogin");
    tx.commit()?;
    Ok(json!({"name":canonical,"token":key}))
}

// Only an interactive terminal may receive a bearer QR. Piped output is often retained as a log.
pub fn first(c: &mut Connection, addr: SocketAddr) -> Result<()> {
    if !std::io::stdout().is_terminal() || !std::io::stdin().is_terminal() {
        if crate::english_console() {
            println!(
                "Open the admin page via LAN or HTTPS for first pairing, or choose Account & devices → Pair my phone."
            );
        } else {
            println!(
                "首次配对请用局域网或 HTTPS 地址登录管理网页，或点击「账号与设备 → 配对我的手机」。"
            );
        }
        return Ok(());
    }
    let base = env::var("QIYUN_PUBLIC_URL").unwrap_or_else(|_| format!("http://{addr}"));
    let base = base.trim_end_matches('/');
    if validate_origin(base).is_err()
        || (addr.ip().is_loopback() && env::var_os("QIYUN_PUBLIC_URL").is_none())
    {
        if crate::english_console() {
            println!(
                "Use a LAN address or set QIYUN_PUBLIC_URL. Generate a code in Account & devices."
            );
        } else {
            println!(
                "手机配对需使用局域网地址或设置 QIYUN_PUBLIC_URL。可在网页「账号与设备」生成配对码。"
            );
        }
        return Ok(());
    }
    let (uid, name): (i64, String) =
        c.query_row("SELECT id,name FROM users WHERE admin=1 LIMIT 1", [], |r| {
            Ok((r.get(0)?, r.get(1)?))
        })?;
    let tx = c.transaction_with_behavior(Immediate)?;
    let (_, qr) = issue(&tx, uid, None, &name, Some(uid), base)?;
    tx.execute("DELETE FROM config WHERE key='first-web-pair'", [])?;
    tx.commit()?;
    let art = qr
        .render::<Dense1x2>()
        .dark_color(Dense1x2::Light)
        .light_color(Dense1x2::Dark)
        .build();
    if crate::english_console() {
        println!(
            "First sign-in · {name} (admin) · {base}\nScan with Qiyun for Android. One use within 5 minutes. Do not share.\n{art}"
        );
    } else {
        println!(
            "首次登录 · {name}（管理员） · {base}\n安卓栖云扫码，5 分钟内仅限一次。请勿分享。\n{art}"
        );
    }
    Ok(())
}
