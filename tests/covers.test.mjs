import test from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import { readFile, writeFile, mkdir, rm } from "node:fs/promises";
import { join } from "node:path";
import { execFileSync } from "node:child_process";
import { setTimeout as delay } from "node:timers/promises";
import ffmpeg from "ffmpeg-static";
import sharp from "sharp";
import { chromium } from "playwright-core";
import { server } from "./helpers.mjs";

const sha = (b) => createHash("sha256").update(b).digest("hex");
const get = async (c, path) => {
  const res = await c.raw(path);
  assert.equal(res.status, 200, path);
  return Buffer.from(await res.arrayBuffer());
};
function part(id, hash, bytes) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(bytes.length);
  return Buffer.concat([Buffer.from(id + hash), len, bytes]);
}
const put = (c, body) => c.raw("/thumb-batch", { method: "PUT", body });
const opts = (mode) => ({
  QIYUN_PROFILE: mode,
  QIYUN_FFMPEG: "",
  QIYUN_PYTHON: "",
});
const src = await readFile("web/cover.jpg");
const jpeg = await sharp(src).resize(300).withMetadata().jpeg().toBuffer();

test("cover ownership, stale receipts, limits, atomic batch, restart, upgrade, purge", async (t) => {
  const config = opts("lite"),
    s = await server(t, config);
  const a = s.client(),
    other = s.client();
  await a.login();
  await a.api("createUser", { name: "second", password: s.password });
  await other.login("second");
  const raw = Buffer.from("opaque video"),
    hash = sha(raw);
  const id = await a.upload("movie.mov", raw),
    ref = part(id, hash, jpeg);
  const second = await a.upload("photo.heic", raw),
    secondRef = part(second, hash, jpeg);
  const txt = await a.upload("file.txt", raw);
  const path = "/thumb/" + id;
  assert.equal((await a.raw(path)).status, 415);
  await a.api("share", { id });
  assert.ok(!(await put(other, ref)).ok);
  assert.ok(!(await put(s.client(), ref)).ok);
  assert.equal(
    (await fetch(s.url + "/thumb-batch", { method: "PUT", body: ref })).status,
    403,
  );
  const large = await sharp(src).resize(513).jpeg().toBuffer();
  for (const bad of [
    Buffer.alloc(0),
    Buffer.alloc(2097153),
    ref.subarray(1),
    ref.subarray(0, -1),
    part(id, "a".repeat(64), jpeg),
    part(id, hash, Buffer.from("broken")),
    part(id, hash, large),
    part(txt, hash, jpeg),
    Buffer.concat([ref, part(second, hash, Buffer.from("broken"))]),
    Buffer.concat(Array(33).fill(ref)),
  ]) {
    assert.ok(!(await put(a, bad)).ok);
  }
  assert.equal((await a.raw(path)).status, 415);
  const batch = Buffer.concat([ref, secondRef]);
  assert.equal((await put(a, batch)).status, 200);
  const cover = await get(a, path);
  const meta = await sharp(cover).metadata();
  assert.equal(meta.format, "jpeg");
  assert.equal(meta.exif, undefined);
  assert.deepEqual(await get(other, path), cover);
  await a.api("share", { id });
  assert.ok(!(await other.raw(path)).ok);
  assert.ok(
    (await put(a, part(id, hash, await sharp(jpeg).flop().jpeg().toBuffer())))
      .ok,
  );
  assert.deepEqual(await get(a, path), cover);
  assert.deepEqual(await get(a, "/file/" + id), raw);
  await a.api("trash", { id });
  assert.ok(!(await put(a, ref)).ok);
  assert.ok(!(await a.raw(path)).ok);
  await a.api("restore", { id });
  config.QIYUN_PROFILE = "performance";
  await s.restart();
  const b = s.client();
  await b.login();
  assert.deepEqual(await get(b, path), cover);
  assert.deepEqual(await get(b, "/thumb/" + second), cover);
  await b.api("trash", { id });
  await b.api("purge", { id });
  assert.ok(!(await b.raw(path)).ok);
  await s.stop();
  const db = new DatabaseSync(join(s.data, ".qiyun", "thumb", "grid.db"), {
    readOnly: true,
  });
  try {
    assert.equal(
      db.prepare("SELECT count(*) n FROM grid WHERE id=?").get(id).n,
      0,
    );
  } finally {
    db.close();
  }
});
test("cache unavailable or erased never corrupts originals; version invalidation on rescan", async (t) => {
  const s = await server(t, opts("lite")),
    c = s.client();
  await c.login();
  const cache = join(s.data, ".qiyun", "thumb", "grid.db");
  await mkdir(cache);
  const id = await c.upload("test.jpg", src);
  assert.equal(
    (await sharp(await get(c, "/thumb/" + id)).metadata()).format,
    "jpeg",
  );
  assert.deepEqual(await get(c, "/file/" + id), src);
  await rm(cache, { recursive: true });
  assert.ok((await put(c, part(id, sha(src), jpeg))).ok);
  await s.stop();
  const path = join(s.data, "admin", "test.jpg");
  const changed = await sharp(src).resize(450, 300).negate().jpeg().toBuffer();
  await writeFile(path, changed);
  execFileSync(process.env.SERVER || "target/release/qiyun", ["--rescan"], {
    env: {
      ...process.env,
      QIYUN_PROFILE: "lite",
      QIYUN_DATA: s.data,
      QIYUN_POOLS: "{}",
    },
  });
  await s.restart();
  const login = s.client();
  await login.login();
  assert.ok(!(await put(login, part(id, sha(src), jpeg))).ok);
  const row = (await login.api("list", { mode: "timeline" })).items[0];
  assert.equal(row.hash, sha(changed));
  assert.deepEqual(await get(login, "/file/" + row.id), changed);
  assert.equal(
    (await sharp(await get(login, "/thumb/" + row.id)).metadata()).width,
    256,
  );
});
test("mode selection, background poster and preview, existing files on upgrade", async (t) => {
  const config = opts("router"),
    s = await server(t, config);
  const a = s.client();
  await a.login();
  const movie = join(s.data, ".qiyun", "probe.mp4");
  execFileSync(ffmpeg, [
    "-loglevel",
    "error",
    "-f",
    "lavfi",
    "-i",
    "testsrc2=size=640x360:rate=24",
    "-t",
    "1",
    "-pix_fmt",
    "yuv420p",
    movie,
  ]);
  const bytes = await readFile(movie),
    video = await a.upload("a.mp4", bytes),
    photo = await a.upload("b.jpg", src);
  assert.equal((await a.raw("/thumb/" + video)).status, 415);
  assert.equal((await a.raw("/preview/" + photo)).status, 415);
  config.QIYUN_FFMPEG = ffmpeg;
  config.QIYUN_PROFILE = "standard";
  await s.restart();
  let ready = false;
  for (let i = 0; i < 80 && !ready; i++) {
    await delay(150);
    let db;
    try {
      db = new DatabaseSync(join(s.data, ".qiyun", "thumb", "grid.db"), {
        readOnly: true,
      });
      ready =
        db.prepare("SELECT count(*) AS n FROM grid").get().n === 2 &&
        db.prepare("SELECT count(*) AS n FROM previews").get().n === 1;
    } catch {
    } finally {
      db?.close();
    }
  }
  assert.ok(ready, "background generation before first GET");
  const b = s.client();
  await b.login();
  const poster = await get(b, "/thumb/" + video);
  assert.equal((await sharp(poster).metadata()).width, 480);
  assert.ok(
    (await sharp(await get(b, "/preview/" + photo)).metadata()).width <= 1440,
  );
  assert.deepEqual(await get(b, "/file/" + video), bytes);
  config.QIYUN_PROFILE = "lite";
  await s.restart();
  const c = s.client();
  await c.login();
  assert.deepEqual(await get(c, "/thumb/" + video), poster);
});
test("Web renders uploaded JPEG and video posters in lite mode even when transcode is off", async (t) => {
  const s = await server(t, opts("lite")),
    movie = join(s.data, ".qiyun", "web.mp4");
  execFileSync(ffmpeg, [
    "-loglevel",
    "error",
    "-f",
    "lavfi",
    "-i",
    "testsrc2=size=640x360:rate=24",
    "-t",
    "1",
    "-pix_fmt",
    "yuv420p",
    movie,
  ]);
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const p = await browser.newPage();
  p.setDefaultTimeout(14000);
  const errors = [],
    sidecars = [];
  p.on("pageerror", (e) => errors.push(e.message));
  p.on("response", (r) => {
    if (r.url().endsWith("/thumb-batch")) sidecars.push(r.status());
  });
  await p.goto(s.url);
  await p.fill("#signin [name=name]", "admin");
  await p.fill("#signin [name=password]", s.password);
  await p.click("#signin .primary");
  await p.waitForSelector("#home:visible");
  await p.setInputFiles("#pick", [
    { name: "a.jpg", mimeType: "image/jpeg", buffer: src },
    { name: "b.jpg", mimeType: "image/jpeg", buffer: jpeg },
    { name: "c.mp4", mimeType: "video/mp4", buffer: await readFile(movie) },
  ]);
  await p.waitForFunction(() =>
    document.querySelector(".art.video video")?.poster.includes("/thumb/"),
  );
  assert.deepEqual(sidecars, [200, 200]);
  assert.deepEqual(errors, []);
  const a = s.client();
  await a.login();
  const rows = (await a.api("list", { mode: "timeline" })).items;
  assert.equal(rows.length, 3);
  for (const row of rows)
    assert.ok(
      (await sharp(await get(a, "/thumb/" + row.id)).metadata()).width <= 320,
    );
  // A movie backed up by an older device can be repaired from a visible frame.
  const old = await a.upload("old.mp4", await readFile(movie));
  const repair = p.waitForResponse(
    (r) => r.url().endsWith("/thumb-batch") && r.status() === 200,
  );
  await p.reload();
  await repair;
  assert.equal((await a.raw("/thumb/" + old)).status, 200);
  await p.route("**/thumb-batch", (r) => r.fulfill({ status: 503 }));
  await p.setInputFiles("#pick", [
    { name: "optional.jpg", mimeType: "image/jpeg", buffer: src },
  ]);
  await p.waitForSelector('[aria-label="打开 optional.jpg"]');
  const after = (await a.api("list", { mode: "timeline" })).items;
  assert.equal(after.length, 5);
  assert.deepEqual(
    await get(a, "/file/" + after.find((f) => f.name === "optional.jpg").id),
    src,
  );
  assert.equal(await p.locator("#queue .bad").count(), 0);
});
