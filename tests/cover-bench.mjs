// Local release build only. node --test tests/cover-bench.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFile } from "node:fs/promises";
import { server } from "./helpers.mjs";
import sharp from "sharp";
import ffmpeg from "ffmpeg-static";

const base = await sharp(await readFile("web/cover.jpg"))
  .resize(2048, 1536)
  .jpeg({ progressive: false })
  .toBuffer();
const jpeg = await sharp(base).resize(320).jpeg({ quality: 78 }).toBuffer();
const files = Array.from({ length: 64 }, (_, i) =>
  Buffer.concat([base, Buffer.from([i])]),
);
const hash = (b) => createHash("sha256").update(b).digest("hex");
const length = (n) => {
  const buf = Buffer.alloc(4);
  buf.writeUInt32BE(n);
  return buf;
};
const chunks = [];
for (let i = 0; i < files.length; i += 16) {
  const group = files.slice(i, i + 16);
  const header = Buffer.from(
    JSON.stringify(
      group.map((b, j) => ({
        name: i + j + ".jpg",
        folders: ["bench"],
        modified: 1,
        size: b.length,
        sha256: hash(b),
      })),
    ),
  );
  chunks.push(Buffer.concat([length(header.length), header, ...group]));
}
for (const mode of ["lite-legacy", "lite", "standard", "performance", "auto"]) {
  test("64 images / " + mode, async (t) => {
    const profile = mode === "lite-legacy" ? "lite" : mode;
    const s = await server(t, {
      QIYUN_PROFILE: profile,
      QIYUN_FFMPEG: ffmpeg,
      QIYUN_PYTHON: "",
    });
    const a = s.client();
    await a.login();
    const { thumbnails: p } = await a.api("me");
    assert.equal(p.v, 1);
    assert.equal(p.auto, mode === "auto");
    if (mode !== "auto") assert.equal(p.mode, profile);
    assert.equal(p.client, p.mode === "lite");
    assert.equal(p.video, p.mode === "lite");
    assert.ok(p.workers >= 1 && p.workers <= 8);
    const ids = [];
    let bytes = 0,
      upload = 0,
      aux = 0;
    for (const chunk of chunks) {
      const start = performance.now();
      const res = await a.raw("/batch", { method: "PUT", body: chunk });
      assert.equal(res.status, 200);
      const rows = (await res.json()).items;
      upload += performance.now() - start;
      ids.push(...rows.map((r) => r.id));
      if (p.client && mode !== "lite-legacy") {
        const tick = performance.now();
        const frame = Buffer.concat(
          rows.flatMap((r) => [
            Buffer.from(r.id + r.sha256),
            length(jpeg.length),
            jpeg,
          ]),
        );
        assert.ok(
          (await a.raw("/thumb-batch", { method: "PUT", body: frame })).ok,
        );
        aux += performance.now() - tick;
        bytes += frame.length;
      }
    }
    async function grid() {
      const start = performance.now();
      const timings = [];
      for (let i = 0; i < 64; i += 6)
        await Promise.all(
          ids.slice(i, i + 6).map(async (id) => {
            const tick = performance.now();
            const res = await a.raw("/thumb/" + id);
            assert.equal(res.status, 200);
            const data = Buffer.from(await res.arrayBuffer());
            assert.equal(data.readUInt16BE(0), 0xffd8);
            timings.push(performance.now() - tick);
          }),
        );
      return [
        Math.round(performance.now() - start),
        Number(timings.sort((a, b) => a - b)[60].toFixed(2)),
      ];
    }
    const initial = await grid(),
      hot = await grid();
    for (const [i, id] of ids.entries())
      assert.equal(
        hash(Buffer.from(await (await a.raw("/file/" + id)).arrayBuffer())),
        hash(files[i]),
      );
    assert.equal((await a.api("pending")).length, 0);
    console.log(
      JSON.stringify({
        mode,
        selected: p.mode,
        workers: p.workers,
        bytes: files.reduce((n, b) => n + b.length, 0),
        extra: bytes,
        uploadMs: Math.round(upload),
        coverMs: Math.round(aux),
        initial,
        hot,
        verified: ids.length,
      }),
    );
  });
}
