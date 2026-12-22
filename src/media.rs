use super::*;
use axum::extract::Request;
use percent_encoding::{NON_ALPHANUMERIC, utf8_percent_encode};
use tower::ServiceExt;
use tower_http::services::ServeFile;

pub fn format(name: &str) -> (&'static str, &'static str) {
    match name
        .rsplit_once('.')
        .map(|p| p.1.to_ascii_lowercase())
        .as_deref()
        .unwrap_or_default()
    {
        "jpg" | "jpeg" => ("image", "image/jpeg"),
        "png" => ("image", "image/png"),
        "webp" => ("image", "image/webp"),
        "gif" => ("image", "image/gif"),
        "heic" | "hif" => ("image", "image/heic"),
        "heif" => ("image", "image/heif"),
        "dng" | "raw" | "arw" | "nef" | "cr2" | "cr3" | "raf" | "rw2" | "orf" | "pef" | "srw" => {
            ("image", "application/octet-stream")
        }
        "avi" => ("video", "video/x-msvideo"),
        "mts" | "m2ts" => ("video", "video/mp2t"),
        "avif" => ("image", "image/avif"),
        "bmp" => ("image", "image/bmp"),
        "mp4" | "m4v" => ("video", "video/mp4"),
        "webm" => ("video", "video/webm"),
        "mov" => ("video", "video/quicktime"),
        "mkv" => ("video", "video/x-matroska"),
        "mp3" => ("audio", "audio/mpeg"),
        "wav" => ("audio", "audio/wav"),
        "ogg" => ("audio", "audio/ogg"),
        "flac" => ("audio", "audio/flac"),
        "m4a" => ("audio", "audio/mp4"),
        _ => ("doc", "application/octet-stream"),
    }
}
pub fn authorized(c: &Connection, id: &str, user: i64) -> Result<String> {
    Ok(c.query_row("SELECT name FROM files WHERE id=?1 AND (uid=?2 OR shared=1 OR (kind IN ('image','video') AND EXISTS(SELECT 1 FROM members m JOIN albums a ON m.album=a.id LEFT JOIN album_roles r ON r.album=a.id AND r.uid=?2 WHERE m.file=files.id AND (a.owner=?2 OR r.uid=?2)))) AND trash=0 AND ready=1 AND kind<>'folder'",params![id,user],|r|r.get(0)).optional()?.ok_or(Client("文件不存在或未分享"))?)
}
pub async fn access(app: App, id: String, h: HeaderMap) -> Result<(String, PathBuf)> {
    tokio::task::spawn_blocking(move || {
        let c = app.db()?;
        let u = auth(&c, &h)?;
        Ok((authorized(&c, &id, u.id)?, app.blob(&c, &id)?))
    })
    .await?
}
pub async fn file(State(app): State<App>, Path(id): Path<String>, req: Request) -> Response {
    let (name, object) = match access(app.clone(), id.clone(), req.headers().clone()).await {
        Ok(n) => n,
        Err(e) => return error(e),
    };
    serve(name, object, req).await
}
pub async fn serve(name: String, object: PathBuf, req: Request) -> Response {
    let (kind, mime) = format(&name);
    let how = if kind == "doc" || req.uri().query() == Some("download") {
        "attachment"
    } else {
        "inline"
    };
    let mut res = ServeFile::new(object)
        .oneshot(req)
        .await
        .unwrap()
        .into_response();
    res.headers_mut()
        .insert("content-type", mime.parse().unwrap());
    let value = format!(
        "{how}; filename*=UTF-8''{}",
        utf8_percent_encode(&name, NON_ALPHANUMERIC)
    );
    res.headers_mut()
        .insert("content-disposition", value.parse().unwrap());
    res
}
pub async fn thumb(State(app): State<App>, Path(id): Path<String>, req: Request) -> Response {
    let (name, object) = match access(app.clone(), id.clone(), req.headers().clone()).await {
        Ok(n) => n,
        Err(e) => return error(e),
    };
    preview(app, id, name, object, req).await
}
pub async fn preview(
    app: App,
    id: String,
    name: String,
    object: PathBuf,
    req: Request,
) -> Response {
    if format(&name).0 == "video" {
        return derivative::deliver(app, id, "poster".into(), object, req).await;
    }
    if derivative::special(&name) {
        return derivative::deliver(app, id, "small".into(), object, req).await;
    }
    if format(&name).0 != "image" {
        return StatusCode::NOT_FOUND.into_response();
    }
    let path = app.root.join("thumb").join(&id);
    let cache = path.clone();
    let guard = app.images.clone().acquire_owned().await.unwrap();
    let result = tokio::task::spawn_blocking(move || -> Result<()> {
        let _guard = guard;
        if cache.is_file() {
            return Ok(());
        }
        let img = thumbnail(&object)?;
        let temp = cache.with_extension("tmp");
        img.to_rgb8()
            .save_with_format(&temp, image::ImageFormat::Jpeg)?;
        fs::rename(temp, cache)?;
        Ok(())
    })
    .await;
    if !matches!(result, Ok(Ok(()))) {
        return StatusCode::UNSUPPORTED_MEDIA_TYPE.into_response();
    }
    let mut res = ServeFile::new(path)
        .oneshot(req)
        .await
        .unwrap()
        .into_response();
    res.headers_mut()
        .insert("content-type", "image/jpeg".parse().unwrap());
    res
}

fn thumbnail(path: &std::path::Path) -> Result<image::DynamicImage> {
    use image::ImageDecoder;
    let lite = router_mode();
    let side = if lite { 256 } else { 420 };
    let mut reader = image::ImageReader::open(path)?.with_guessed_format()?;
    if lite {
        ensure!(
            fs::metadata(path)?.len() <= 32 * 1024 * 1024,
            "thumbnail input limit"
        );
        if reader.format() == Some(image::ImageFormat::Jpeg) {
            return scaled_jpeg(reader.into_inner(), side);
        }
    }
    let mut limits = image::Limits::default();
    limits.max_alloc = Some(if lite { 16 } else { 96 } * 1024 * 1024);
    limits.max_image_width = Some(if lite { 6144 } else { 12000 });
    limits.max_image_height = limits.max_image_width;
    reader.limits(limits);
    let mut decoder = reader.into_decoder()?;
    if lite {
        ensure!(
            decoder.total_bytes() <= 16 * 1024 * 1024,
            "decoded size limit"
        );
    }
    let orientation = decoder.orientation().ok();
    let mut img = image::DynamicImage::from_decoder(decoder)?.thumbnail(side, side);
    if let Some(o) = orientation {
        img.apply_orientation(o);
    }
    Ok(img)
}

// Use reduced IDCT for camera JPEGs instead of allocating the full RGB frame.
// Progressive JPEGs still retain coefficients for all scans, so cap them separately.
fn scaled_jpeg(src: impl std::io::Read, side: u32) -> Result<image::DynamicImage> {
    use image::{DynamicImage, ImageBuffer, metadata::Orientation};
    use jpeg_decoder::{CodingProcess, Decoder, PixelFormat};
    let mut decoder = Decoder::new(src);
    decoder.set_max_decoding_buffer_size(4 * 1024 * 1024);
    decoder.read_info()?;
    let info = decoder.info().ok_or(Client("缺少图片信息"))?;
    let max = match info.coding_process {
        CodingProcess::DctSequential => 52_000_000u32,
        CodingProcess::DctProgressive => 3_000_000,
        _ => bail!("unsupported JPEG encoding"),
    };
    ensure!(
        info.width <= 16000
            && info.height <= 16000
            && u32::from(info.width) * u32::from(info.height) <= max,
        "JPEG dimensions"
    );
    let (w, h) = decoder.scale(side as u16, side as u16)?;
    let pixels = decoder.decode()?;
    let img = match info.pixel_format {
        PixelFormat::RGB24 => {
            ImageBuffer::from_raw(w.into(), h.into(), pixels).map(DynamicImage::ImageRgb8)
        }
        PixelFormat::L8 => {
            ImageBuffer::from_raw(w.into(), h.into(), pixels).map(DynamicImage::ImageLuma8)
        }
        _ => None,
    }
    .ok_or(Client("不支持此颜色格式"))?;
    let mut thumb = img.thumbnail(side, side);
    if let Some(o) = decoder.exif_data().and_then(Orientation::from_exif_chunk) {
        thumb.apply_orientation(o);
    }
    Ok(thumb)
}
