import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import sharp from "sharp";
import { chromium } from "playwright-core";
import { server } from "./helpers.mjs";
test("编辑保留原件及拍摄日期，回忆与年度回顾只取本账号可用影像", async (t) => {
  const { client, url, password } = await server(t);
  const a = client(),
    b = client();
  await a.login();
  await a.api("createUser", { name: "other", password });
  await b.login("other");
  const picture = await sharp(await readFile("web/cover.jpg"))
    .resize(640, 480, { fit: "cover" })
    .jpeg()
    .toBuffer();
  const when = (i) => Date.UTC(2023, i, 12, 10) / 1000;
  const ids = [];
  for (let i = 0; i < 4; i++)
    ids.push(
      await a.upload("测试" + i + ".jpg", picture, { modified: when(i) }),
    );
  await a.api("share", { id: ids[0] });
  await a.api("favorite", { ids: [ids[1]], on: true });
  await a.api("trash", { id: ids[3] });
  const arg = {
    id: ids[0],
    turns: 1,
    zoom: 1.5,
    x: 1,
    y: 0,
    ratio: "square",
    preset: "mono",
    light: 8,
  };
  await assert.rejects(b.api("editPhoto", arg));
  await assert.rejects(a.api("editPhoto", { ...arg, x: -2 }));
  const updated = await a.api("editPhoto", arg);
  assert.equal(updated.width, 320);
  assert.equal(updated.height, 320);
  assert.notEqual(updated.id, ids[0]);
  const before = await a.raw("/file/" + ids[0]);
  assert.deepEqual(Buffer.from(await before.arrayBuffer()), picture);
  const copy = Buffer.from(
    await (await a.raw("/file/" + updated.id)).arrayBuffer(),
  );
  const { data, info } = await sharp(copy)
    .raw()
    .toBuffer({ resolveWithObject: true });
  assert.equal(info.width, 320);
  assert.equal(data[900], data[901]);
  assert.ok(!(await b.raw("/file/" + updated.id)).ok);
  const list = (await a.api("list", { mode: "timeline" })).items;
  assert.equal(list.find((f) => f.id === updated.id).shot, when(0));
  assert.deepEqual((await b.api("stories")).stories, []);
  const stories = (await a.api("stories")).stories;
  assert.equal(stories[0].name, "2023 年度回顾");
  assert.equal(stories[0].slides, 3);
  assert.equal(stories[0].photos, 4);
  assert.equal(stories[0].favorites, 1);
  assert.equal(stories[0].days, 3);
  assert.ok(stories.some((s) => !s.annual));
  const story = { mode: "story", parent: stories[0].id };
  assert.deepEqual(
    (await a.api("list", story)).items.map((f) => f.id),
    ids.slice(0, 3),
  );
  await assert.rejects(b.api("list", story));
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const p = await browser.newPage({ viewport: { width: 390, height: 844 } });
  const errors = [];
  p.on("pageerror", (e) => errors.push(e.message));
  p.setDefaultTimeout(9500);
  await p.goto(url);
  await p.fill("#signin [name=name]", "admin");
  await p.fill("#signin [name=password]", password);
  await p.click("#signin .primary");
  await p.click('[aria-label="打开 测试0.jpg"]');
  await p.click('[data-act="editPic"]');
  await p.selectOption("#cropRatio", "square");
  await p.click('[data-look="warm"]');
  await p.waitForFunction(() => {
    const c = document.querySelector(".editStage canvas");
    return c.width > 0 && c.width === c.height;
  });
  await p.click("#saveEdit");
  await p.waitForFunction(
    () => document.querySelectorAll(".day .item").length === 5,
  );
  await p.click("#dock [data-id=explore]");
  await p.click('[data-story="0"]');
  await p.waitForFunction(
    () => document.querySelector(".projection img")?.naturalWidth > 0,
  );
  await p.click("#autoSlide");
  await p.click("#nextSlide");
  assert.ok((await p.textContent(".projection b")).includes("2 / 3"));
  assert.deepEqual(errors, []);
});
