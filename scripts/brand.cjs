// Derive the packaged icons from one full-bleed master, always in a single resize.
const sharp = require("sharp");
const { mkdir, writeFile } = require("node:fs/promises");
const { dirname } = require("node:path");
const master = "brand/qiyun.svg";
const paper = "#f9f5ed";

async function save(path, bytes) {
  await mkdir(dirname(path), { recursive: true });
  await writeFile(path, bytes);
}

function size(px) {
  return sharp(master, { density: 144 })
    .resize(px, px)
    .flatten({ background: paper })
    .png({ compressionLevel: 9 });
}

async function build() {
  const mark = await sharp(master)
    .extract({ left: 210, top: 210, width: 860, height: 860 })
    .resize(256)
    .png()
    .toBuffer();
  await save("web/symbol.png", mark);
  await save("android/res/drawable-nodpi/qiyun_mark.png", mark);
  const icon = await size(192).toBuffer();
  await save("web/qiyun.png", icon);
  await save("android/res/mipmap-xxxhdpi/ic_launcher.png", icon);
  // A 72dp viewport within the adaptive icon's 108dp canvas.
  await save(
    "android/res/drawable-nodpi/qiyun_front.png",
    await sharp(master)
      .resize(432)
      .extend({
        top: 108,
        bottom: 108,
        left: 108,
        right: 108,
        background: "#00000000",
      })
      .png()
      .toBuffer(),
  );
  await save("brand/qiyun-master.png", await size(1280).toBuffer());
  await save("brand/qiyun-512.png", await size(512).toBuffer());
  await save(
    "web/morning.png",
    await sharp("brand/morning.svg").png({ compressionLevel: 9 }).toBuffer(),
  );

  // ICO directory followed by independent lossless PNG images.
  const sizes = [16, 24, 32, 48, 64, 128, 256];
  const directory = Buffer.alloc(6 + sizes.length * 16);
  directory.writeUInt16LE(1, 2);
  directory.writeUInt16LE(sizes.length, 4);
  const chunks = [directory];
  let offset = directory.length;
  for (const [i, px] of sizes.entries()) {
    const png = await size(px).toBuffer();
    const entry = 6 + i * 16;
    directory[entry] = directory[entry + 1] = px % 256;
    directory.writeUInt16LE(1, entry + 4);
    directory.writeUInt16LE(32, entry + 6);
    directory.writeUInt32LE(png.length, entry + 8);
    directory.writeUInt32LE(offset, entry + 12);
    chunks.push(png);
    offset += png.length;
  }
  await save("web/favicon.ico", Buffer.concat(chunks));
}
build().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
