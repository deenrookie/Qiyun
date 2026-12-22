use super::*;
use image::{DynamicImage, ImageDecoder, codecs::jpeg::JpegEncoder};
use std::io::Write;

fn value(v: &Value, k: &str, default: f64, min: f64, max: f64) -> Result<f64> {
    let n = match v.get(k) {
        None => default,
        Some(raw) => raw.as_f64().ok_or(Client("编辑参数无效"))?,
    };
    ensure!((min..=max).contains(&n), Client("裁剪范围无效"));
    Ok(n)
}
fn render(path: PathBuf, v: &Value) -> Result<(Vec<u8>, u32, u32)> {
    let mut reader = image::ImageReader::open(path)?.with_guessed_format()?;
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(20000);
    limits.max_image_height = Some(20000);
    limits.max_alloc = Some(176 * 1024 * 1024);
    reader.limits(limits);
    let mut decoder = reader
        .into_decoder()
        .map_err(|_| Client("暂不支持编辑这种格式"))?;
    ensure!(
        decoder.total_bytes() <= 150 * 1024 * 1024,
        Client("分辨率过高，无法编辑")
    );
    let orientation = decoder.orientation().ok();
    let mut image = DynamicImage::from_decoder(decoder)?;
    if let Some(o) = orientation {
        image.apply_orientation(o);
    }
    image = match v["turns"].as_u64().unwrap_or_default() {
        0 => image,
        1 => image.rotate90(),
        2 => image.rotate180(),
        3 => image.rotate270(),
        _ => bail!(Client("旋转角度无效")),
    };
    let w = image.width() as f64;
    let h = image.height() as f64;
    let ratio = match strval(v, "ratio") {
        "" | "original" => w / h,
        "square" => 1.,
        "portrait" => 0.8,
        "landscape" => 4. / 3.,
        "wide" => 16. / 9.,
        _ => bail!(Client("裁剪比例无效")),
    };
    let zoom = value(v, "zoom", 1., 1., 4.)?;
    let cw = ((h * ratio).min(w) / zoom).round().max(1.);
    let ch = ((w / ratio).min(h) / zoom).round().max(1.);
    let x = ((w - cw) * value(v, "x", 0.5, 0., 1.)?).round();
    let y = ((h - ch) * value(v, "y", 0.5, 0., 1.)?).round();
    let crop = image.crop_imm(x as u32, y as u32, cw as u32, ch as u32);
    drop(image);
    let mut out = crop.into_rgb8();
    let preset = strval(v, "preset");
    ensure!(
        matches!(preset, "" | "natural" | "warm" | "cool" | "mono" | "fade"),
        Client("滤镜无效")
    );
    let light = value(v, "light", 0., -60., 60.)? as f32;
    for pixel in out.pixels_mut() {
        let [r, g, b] = pixel.0.map(|x| x as f32);
        let rgb = match preset {
            "warm" => [r + 14., g + 4., b - 12.],
            "cool" => [r - 12., g + 3., b + 15.],
            "mono" => [r * 0.299 + g * 0.587 + b * 0.114; 3],
            "fade" => [r, g, b].map(|n| n * 0.82 + 25.),
            _ => [r, g, b],
        };
        pixel.0 = rgb.map(|n| (n + light).round().clamp(0., 255.) as u8);
    }
    let mut bytes = Vec::new();
    JpegEncoder::new_with_quality(&mut bytes, 94).encode_image(&out)?;
    Ok((bytes, out.width(), out.height()))
}
pub fn edit(app: &App, c: &mut Connection, u: i64, v: &Value) -> Result<Value> {
    let id = strval(v, "id");
    let (name,hash,shot):(String,String,i64)=c.query_row("SELECT f.name,f.hash,coalesce(d.shot,f.created) FROM files f LEFT JOIN details d ON d.file=f.id WHERE f.id=? AND f.uid=? AND f.kind='image' AND f.trash=0 AND f.ready=1",params![id,u],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?))).optional()?.ok_or(Client("只能编辑自己的云端照片"))?;
    let _guard = app
        .images
        .try_acquire()
        .map_err(|_| Client("正在生成预览，请稍后再试"))?;
    let mut path = app.blob(c, id)?;
    ensure!(
        library::checksum(fs::File::open(&path)?)? == hash,
        Client("原件已更改，请重新扫描")
    );
    if derivative::special(&name) {
        path = derivative::display(app, c, id, &path)?;
    }
    let (bytes, width, height) = render(path, v)?;
    let stem = name
        .rsplit_once('.')
        .map_or(name.as_str(), |p| p.0)
        .chars()
        .take(52)
        .collect::<String>();
    let parent: String = c
        .query_row(
            "SELECT parent FROM files WHERE id=? AND uid=? AND hash=? AND ready=1 AND trash=0",
            params![id, u, hash],
            |r| r.get(0),
        )
        .optional()?
        .ok_or(Client("照片已变化，请刷新"))?;
    let created = library::dispatch(
        app,
        c,
        u,
        &json!({"action":"begin","parent":parent,"name":format!("{stem}-编辑.jpg"),"size":bytes.len(),"sha256":format!("{:x}",Sha256::digest(&bytes)),"modified":shot}),
    )?;
    let key = strval(&created, "id");
    let mut save = || -> Result<()> {
        let mut stream = fs::OpenOptions::new()
            .create_new(true)
            .write(true)
            .open(app.blob(c, key)?)?;
        stream.write_all(&bytes)?;
        stream.sync_all()?;
        drop(stream);
        library::dispatch(app, c, u, &json!({"action":"finish","id":key}))?;
        Ok(())
    };
    if let Err(e) = save() {
        let _ = library::dispatch(app, c, u, &json!({"action":"cancel","id":key}));
        return Err(e);
    }
    let new_name: String = c.query_row("SELECT name FROM files WHERE id=?", [key], |r| r.get(0))?;
    Ok(json!({"id":key,"name":new_name,"width":width,"height":height}))
}
