use super::*;
use axum::extract::Request;
use std::{
    collections::HashMap,
    io::{Read, Seek, SeekFrom},
    process::{Command, Stdio},
    sync::{Mutex, OnceLock},
    time::{Duration, Instant},
};
const SCRIPT: &str = include_str!("../scripts/convert.py");
static FFMPEG: OnceLock<Option<PathBuf>> = OnceLock::new();
static JOBS: OnceLock<Mutex<HashMap<PathBuf, Option<Instant>>>> = OnceLock::new();
pub fn python() -> Option<PathBuf> {
    if router_mode() {
        return None;
    }
    env::var_os("QIYUN_PYTHON")
        .map(PathBuf::from)
        .filter(|p| p.is_absolute() && p.is_file())
}
pub fn command(path: &PathBuf) -> Command {
    let mut cmd = Command::new(path);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x08000000);
    }
    cmd.stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    for key in ["QIYUN_PASSWORD", "QIYUN_ADMIN", "QIYUN_POOLS"] {
        cmd.env_remove(key);
    }
    cmd
}
fn ffmpeg() -> Option<&'static PathBuf> {
    if router_mode() {
        return None;
    }
    FFMPEG
        .get_or_init(|| {
            if let Some(path) = env::var_os("QIYUN_FFMPEG")
                .map(PathBuf::from)
                .filter(|p| p.is_absolute() && p.is_file())
            {
                return Some(path);
            }
            let out = command(&python()?)
                .args(["-I", "-c", SCRIPT, "ffmpeg"])
                .stdout(Stdio::piped())
                .env("PYTHONIOENCODING", "utf-8")
                .output()
                .ok()?;
            let path = PathBuf::from(String::from_utf8(out.stdout).ok()?.trim());
            (out.status.success() && path.is_absolute() && path.is_file()).then_some(path)
        })
        .as_ref()
}
pub fn capabilities() -> Value {
    // A configured interpreter alone does not guarantee the decoders are installed.
    static PHOTO: OnceLock<bool> = OnceLock::new();
    let photo = PHOTO.get_or_init(|| python().is_some_and(|path| {
        let mut probe=command(&path);
        probe.args(["-I","-c","import importlib.util as u; exit_code = int(not all(u.find_spec(m) for m in ('PIL','pillow_heif','rawpy'))); raise SystemExit(exit_code)"]);
        run(probe,5).is_ok()
    }));
    json!({"video":ffmpeg().is_some(),"photo":photo})
}
pub fn special(name: &str) -> bool {
    matches!(
        name.rsplit('.')
            .next()
            .unwrap_or_default()
            .to_ascii_lowercase()
            .as_str(),
        "heif"
            | "heic"
            | "hif"
            | "avif"
            | "dng"
            | "raw"
            | "arw"
            | "nef"
            | "cr2"
            | "cr3"
            | "raf"
            | "rw2"
            | "orf"
            | "pef"
            | "srw"
    )
}
pub fn motion_offset(path: &std::path::Path) -> Option<u64> {
    let mut f = fs::File::open(path).ok()?;
    let len = f.metadata().ok()?.len();
    let start = len.saturating_sub(48 * 1024 * 1024);
    f.seek(SeekFrom::Start(start)).ok()?;
    let mut bytes = Vec::new();
    f.take(48 * 1024 * 1024).read_to_end(&mut bytes).ok()?;
    for (i, tag) in bytes.windows(4).enumerate() {
        if tag != b"ftyp" || i < 4 || start + i as u64 <= 32 {
            continue;
        }
        let size = u32::from_be_bytes(bytes[i - 4..i].try_into().ok()?) as usize;
        if (16..=256).contains(&size)
            && i + size + 4 < bytes.len()
            && matches!(
                &bytes[i + size..i + size + 4],
                b"moov" | b"mdat" | b"free" | b"wide" | b"skip"
            )
        {
            return Some(start + i as u64 - 4);
        }
    }
    None
}
fn run(mut cmd: Command, timeout: u64) -> Result<()> {
    let mut child = cmd.spawn()?;
    let t = Instant::now();
    loop {
        if let Some(status) = child.try_wait()? {
            ensure!(status.success(), Client("无法转换该媒体，请下载原件"));
            return Ok(());
        }
        if t.elapsed().as_secs() > timeout {
            let _ = child.kill();
            let _ = child.wait();
            bail!(Client("转换超时"));
        }
        std::thread::sleep(Duration::from_millis(80));
    }
}
// Probe with an actual frame, not the encoder list (compiled-in support may
// have no usable driver). Only an explicit transcode ever starts this probe.
fn hardware_encoder() -> Option<&'static str> {
    static ENCODER: OnceLock<Option<&'static str>> = OnceLock::new();
    if !adaptive::policy().fast() {
        return None;
    }
    *ENCODER.get_or_init(|| {
        let path = ffmpeg()?;
        ["h264_nvenc", "h264_qsv", "h264_videotoolbox", "h264_amf"]
            .into_iter()
            .find(|encoder| {
                let mut cmd = command(path);
                cmd.args([
                    "-nostdin",
                    "-loglevel",
                    "error",
                    "-f",
                    "lavfi",
                    "-i",
                    "color=size=320x240:rate=1",
                    "-frames:v",
                    "1",
                    "-c:v",
                    encoder,
                    "-f",
                    "null",
                    "-",
                ]);
                run(cmd, 4).is_ok()
            })
    })
}
pub(super) fn convert(mode: &str, source: &PathBuf, tmp: &PathBuf) -> Result<()> {
    if matches!(mode, "720" | "1080")
        && let Some(codec) = hardware_encoder()
        && convert_with(mode, source, tmp, Some(codec)).is_ok()
    {
        return Ok(());
    }
    convert_with(mode, source, tmp, None)
}
fn convert_with(mode: &str, source: &PathBuf, tmp: &PathBuf, codec: Option<&str>) -> Result<()> {
    if mode == "motion" {
        let at = motion_offset(source).ok_or(Client("没有内嵌动态片段"))?;
        let mut input = fs::File::open(source)?;
        input.seek(SeekFrom::Start(at))?;
        std::io::copy(
            &mut input.take(48 * 1024 * 1024),
            &mut fs::File::create(tmp)?,
        )?;
    } else if matches!(mode, "small" | "display") {
        let mut cmd = command(&python().ok_or(Client("未启用照片兼容组件"))?);
        cmd.env("OMP_NUM_THREADS", "2")
            .args(["-I", "-c", SCRIPT, mode])
            .arg(source)
            .arg(tmp);
        run(cmd, 120)?;
    } else {
        let mut cmd = command(ffmpeg().ok_or(Client("未配置视频转换组件"))?);
        cmd.args([
            "-nostdin",
            "-loglevel",
            "error",
            "-y",
            "-protocol_whitelist",
            "file",
            "-format_whitelist",
            "mov,matroska,webm,avi,mpegts,mpeg,flv,asf",
            "-threads",
            "2",
            "-filter_threads",
            "2",
            "-i",
        ])
        .arg(source)
        .args(["-map", "0:v:0", "-map_metadata", "-1", "-sn", "-dn"]);
        if mode == "poster" {
            cmd.args([
                "-frames:v",
                "1",
                "-vf",
                "scale=480:480:force_original_aspect_ratio=decrease",
                "-q:v",
                "3",
                "-c:v",
                "mjpeg",
                "-f",
                "image2",
                "-update",
                "1",
            ]);
        } else {
            let (w, h) = if mode == "720" {
                (1280, 720)
            } else {
                (1920, 1080)
            };
            let scale = format!(
                "scale=w='min(iw,if(gte(iw,ih),{w},{h}))':h='min(ih,if(gte(iw,ih),{h},{w}))':force_original_aspect_ratio=decrease:force_divisible_by=2,setsar=1"
            );
            cmd.args(["-map", "0:a:0?", "-vf", &scale, "-c:v"]);
            if let Some(codec) = codec {
                cmd.args([codec, "-b:v", if mode == "720" { "4M" } else { "7M" }]);
            } else {
                cmd.args([
                    "libx264", "-threads", "2", "-preset", "veryfast", "-crf", "22",
                ]);
            }
            cmd.args([
                "-pix_fmt",
                "yuv420p",
                "-c:a",
                "aac",
                "-ac",
                "2",
                "-b:a",
                "160k",
                "-movflags",
                "+faststart",
                "-f",
                "mp4",
            ]);
        }
        cmd.arg(tmp);
        run(cmd, if mode == "poster" { 90 } else { 7200 })?;
    }
    ensure!(fs::metadata(tmp)?.len() > 0, Client("转换失败"));
    Ok(())
}
fn cache(app: &App, c: &Connection, id: &str, mode: &str) -> Result<PathBuf> {
    native::key(id)?;
    let hash: String = c.query_row(
        "SELECT hash FROM files WHERE id=? AND ready=1 AND trash=0",
        [id],
        |r| r.get(0),
    )?;
    native::key(&hash)?;
    Ok(app
        .root
        .join("thumb")
        .join(format!("{id}.{}.{mode}", &hash[..32])))
}
pub fn clear(app: &App, id: &str) -> Result<()> {
    native::key(id)?;
    app.covers.forget(app, id);
    let folder = app.root.join("thumb");
    for entry in fs::read_dir(folder)? {
        let entry = entry?;
        if entry
            .file_name()
            .to_string_lossy()
            .starts_with(&format!("{id}."))
            && entry.file_type()?.is_file()
        {
            fs::remove_file(entry.path())?;
        }
    }
    Ok(())
}
fn build(app: &App, id: &str, mode: &str, source: &PathBuf, path: &PathBuf) -> Result<()> {
    let tmp = path.with_file_name(format!("{}.part", random()));
    let result = (|| -> Result<()> {
        convert(mode, source, &tmp)?;
        ensure!(
            cache(app, &*app.db()?, id, mode)? == *path,
            Client("原件已变化，请刷新")
        );
        if !path.exists() {
            fs::rename(&tmp, path)?;
        }
        Ok(())
    })();
    if tmp.exists() {
        let _ = fs::remove_file(tmp);
    }
    result
}
pub fn display(app: &App, c: &Connection, id: &str, source: &PathBuf) -> Result<PathBuf> {
    let path = cache(app, c, id, "display")?;
    if !path.exists() {
        build(app, id, "display", source, &path)?;
    }
    Ok(path)
}
pub fn prepare(app: &App, c: &Connection, u: i64, v: &Value) -> Result<Value> {
    let id = strval(v, "id");
    let mode = strval(v, "quality");
    ensure!(
        matches!(mode, "720" | "1080"),
        Client("请选择 720p 或 1080p")
    );
    let name = media::authorized(c, id, u)?;
    ensure!(media::format(&name).0 == "video", Client("请选择视频"));
    let path = cache(app, c, id, mode)?;
    if path.is_file() {
        return Ok(json!({"ready":true}));
    }
    ensure!(ffmpeg().is_some(), Client("服务器未配置 FFmpeg"));
    let source = app.blob(c, id)?;
    let jobs = JOBS.get_or_init(|| Mutex::new(HashMap::new()));
    let mut table = jobs.lock().unwrap();
    table.retain(|_, err| err.is_none_or(|t| t.elapsed().as_secs() < 60));
    if let Some(err) = table.get(&path) {
        ensure!(err.is_none(), Client("转码失败，稍后请重试或播放原画"));
        return Ok(json!({"ready":false}));
    }
    ensure!(
        table.values().filter(|v| v.is_none()).count() < 2,
        Client("转码任务繁忙，请稍后再试")
    );
    ensure!(
        fs2::available_space(&app.root)?
            > fs::metadata(&source)?
                .len()
                .saturating_add(128 * 1024 * 1024),
        Client("转码可用空间不足")
    );
    let app = app.clone();
    let id = id.to_owned();
    let mode = mode.to_owned();
    table.insert(path.clone(), None);
    std::thread::spawn(move || {
        let result = build(&app, &id, &mode, &source, &path);
        let mut table = jobs.lock().unwrap();
        if result.is_ok() {
            table.remove(&path);
        } else {
            table.insert(path, Some(Instant::now()));
        }
    });
    Ok(json!({"ready":false}))
}
pub async fn deliver(
    app: App,
    id: String,
    mode: String,
    source: PathBuf,
    req: Request,
) -> Response {
    if router_mode() {
        return StatusCode::UNSUPPORTED_MEDIA_TYPE.into_response();
    }
    let movie = matches!(mode.as_str(), "720" | "1080");
    let video = movie || mode == "motion";
    let guard = app.images.clone().acquire_owned().await.unwrap();
    let task = tokio::task::spawn_blocking(move || -> Result<PathBuf> {
        let _guard = guard;
        let path = cache(&app, &*app.db()?, &id, &mode)?;
        if !path.is_file() {
            ensure!(!movie, Client("请先完成转码"));
            build(&app, &id, &mode, &source, &path)?;
        }
        Ok(path)
    })
    .await
    .map_err(anyhow::Error::from)
    .and_then(|r| r);
    match task {
        Ok(path) => {
            media::serve(
                if video { "clip.mp4" } else { "photo.jpg" }.to_owned(),
                path,
                req,
            )
            .await
        }
        Err(e) => error(e),
    }
}
pub async fn variant(
    State(app): State<App>,
    Path((id, mode)): Path<(String, String)>,
    req: Request,
) -> Response {
    let (name, source) = match media::access(app.clone(), id.clone(), req.headers().clone()).await {
        Ok(f) => f,
        Err(e) => return error(e),
    };
    let valid = match mode.as_str() {
        "720" | "1080" => media::format(&name).0 == "video",
        "motion" => media::format(&name).0 == "image",
        "display" => special(&name),
        _ => false,
    };
    if !valid {
        return StatusCode::NOT_FOUND.into_response();
    }
    deliver(app, id, mode, source, req).await
}
