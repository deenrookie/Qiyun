import { test } from "node:test";
import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import sharp from "sharp";
import { server } from "./helpers.mjs";

test("路由器模式限制高负载任务，保留原件、旋转缩略图与断点上传，可切回完整版", async (t) => {
  const config = { QIYUN_PROFILE: "router", QIYUN_FFMPEG: process.execPath };
  const svc = await server(t, config);
  const a = svc.client();
  await a.login();
  const me = await a.api("me");
  assert.equal(me.profile, "router");
  assert.deepEqual(me.media, { photo: false, video: false });
  assert.equal((await a.api("visionStatus")).available, false);
  for (const action of [
    "visionStart",
    "editPhoto",
    "prepareMedia",
    "curation",
    "discardSimilar",
  ])
    await assert.rejects(a.api(action), /轻量模式/);
  for (const mode of ["semantic", "ocr", "best", "category", "person", "story"])
    await assert.rejects(a.api("list", { mode }), /轻量模式/);
  const bytes = await sharp("web/cover.jpg")
    .resize(4000, 3000)
    .jpeg({ quality: 80, progressive: false })
    .withMetadata({ orientation: 6 })
    .toBuffer();
  const { id } = await a.api("begin", {
    name: "Router.jpg",
    size: bytes.length,
  });
  assert.ok((await a.chunk(id, 0, bytes.subarray(0, 4096))).ok);
  assert.ok((await a.chunk(id, 4096, bytes.subarray(4096))).ok);
  await a.api("finish", { id });
  const raw = async (path) =>
    Buffer.from(await (await a.raw(path)).arrayBuffer());
  assert.deepEqual(await raw("/file/" + id), bytes);
  const info = await sharp(await raw("/thumb/" + id)).metadata();
  assert.deepEqual([info.width, info.height], [192, 256]);
  const calendar = await a.api("calendar", { mode: "image" });
  assert.equal(calendar.profile, "router");
  assert.equal(calendar.total, 1);
  assert.deepEqual((await a.api("stories")).stories, []);
  assert.equal((await a.api("list", { mode: "timeline" })).items[0].lite, true);
  assert.equal((await a.raw("/media/" + id + "/motion")).status, 415);
  const movie = await a.upload("clip.mp4", Buffer.from("video clip test"));
  assert.equal((await a.raw("/media/" + movie + "/720")).status, 415);
  assert.equal((await a.raw("/thumb/" + movie)).status, 415);
  const res = await a.raw("/file/" + movie, {
    headers: { Range: "bytes=2-5" },
  });
  assert.equal(res.status, 206);
  assert.equal(await res.text(), "deo ");
  const big = await sharp("web/cover.jpg")
    .resize(3200, 2200)
    .png({ palette: true, colours: 4 })
    .toBuffer();
  const png = await a.upload("large.png", big);
  assert.equal((await a.raw("/thumb/" + png)).status, 415);
  assert.deepEqual(await raw("/file/" + png), big);
  const b = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => b.close());
  const p = await b.newPage({ viewport: { width: 390, height: 844 } });
  p.setDefaultTimeout(10000);
  const errors = [];
  p.on("pageerror", (e) => errors.push(e.message));
  await p.goto(svc.url);
  await p.fill("#signin [name=name]", "admin");
  await p.fill("#signin [name=password]", svc.password);
  await p.click("#signin .primary");
  await p.click('[aria-label="打开 Router.jpg"]');
  await p.waitForSelector(".playerbar");
  assert.equal(await p.locator("[data-act=editPic]").count(), 0);
  await p.keyboard.press("Escape");
  await p.click("#dock [data-id=explore]");
  await p.waitForSelector(".memories");
  assert.equal(await p.locator(".smartEntry").count(), 0);
  assert.deepEqual(errors, []);
  config.QIYUN_PROFILE = "full";
  delete config.QIYUN_FFMPEG;
  await svc.restart();
  const c = svc.client();
  await c.login();
  assert.equal((await c.api("me")).profile, "full");
  assert.equal((await c.api("list", { mode: "timeline" })).total, 3);
  assert.ok((await c.api("stories")).stories.length > 0);
});
