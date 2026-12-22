import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { server } from "./helpers.mjs";
import sharp from "sharp";
import { chromium } from "playwright-core";
const face = process.env.QIYUN_FACE_TEST;
export async function indexPhotos(a) {
  await a.api("visionStart");
  let s;
  for (let i = 0; i < 120; i++) {
    s = await a.api("visionStatus");
    if (s.error) throw Error(s.error);
    if (s.total === s.done && !s.active) break;
    await new Promise((r) => setTimeout(r, 400));
  }
  assert.equal(s.done, s.total);
  assert.equal(s.failed, 0);
  return s;
}
test(
  "公开样照的本地人脸分组、中文语义、文字检索与索引撤销",
  { skip: !face || !process.env.QIYUN_MODELS },
  async (t) => {
    const { client, password, url } = await server(t);
    const a = client(),
      b = client();
    await a.login();
    await a.api("createUser", { name: "other", password });
    await b.login("other");
    const photo = await readFile(face);
    await a.upload("p1.png", photo);
    await a.upload("p2.jpg", await sharp(photo).resize(426).jpeg().toBuffer());
    const mountain = await a.upload(
      "scene.jpg",
      await readFile("web/cover.jpg"),
    );
    const screenshot = await a.upload(
      "screen.png",
      await readFile("docs/showcase/android-vault-zh.png"),
    );
    assert.equal((await a.api("visionStatus")).enabled, false);
    const s = await indexPhotos(a);
    assert.equal(s.people.length, 1);
    assert.equal(s.people[0].total, 2);
    const id = s.people[0].id;
    await a.api("personName", { id, name: "星辰" });
    await assert.rejects(b.api("personName", { id, name: "bad" }));
    assert.equal(
      (await a.api("list", { mode: "person", parent: id })).total,
      2,
    );
    assert.equal(
      (await b.api("list", { mode: "person", parent: id })).total,
      0,
    );
    assert.equal(
      (await a.api("list", { mode: "semantic", parent: "星空雪山" })).items[0]
        .id,
      mountain,
    );
    assert.equal(
      (await a.api("list", { mode: "ocr", parent: "选择备份文件夹" })).items[0].id,
      screenshot,
    );
    assert.equal(
      (await b.api("list", { mode: "ocr", parent: "选择备份文件夹" })).total,
      0,
    );
    const curate = await a.api("curation");
    assert.ok(
      curate.categories.some((c) => c.name === "人物" && c.total === 2),
    );
    assert.equal(curate.groups.length, 1);
    assert.equal(
      (await a.api("list", { mode: "category", parent: "人物" })).total,
      2,
    );
    assert.ok((await a.api("list", { mode: "best" })).total > 0);
    const group = curate.groups[0];
    const detail = await a.api("curation", { id: group.id });
    const extra = detail.items[1].id;
    const remove = (key, ids) => a.api("discardSimilar", { id: key, ids });
    await assert.rejects(remove(group.id, [group.id]));
    await assert.rejects(remove(group.id, [mountain]));
    await assert.rejects(b.api("curation", { id: group.id }));
    await a.api("favorite", { ids: [extra], on: true });
    await assert.rejects(remove(group.id, [extra]));
    await a.api("favorite", { ids: [extra], on: false });
    if (process.env.QIYUN_CHECK_VISION_UI) {
      const browser = await chromium.launch({
        channel: "chrome",
        headless: true,
      });
      t.after(() => browser.close());
      const p = await browser.newPage({
        viewport: { width: 390, height: 844 },
      });
      p.setDefaultTimeout(8000);
      await p.goto(url);
      await p.fill("#signin [name=name]", "admin");
      await p.fill("#signin [name=password]", password);
      await p.click("#signin .primary");
      await p.click("#dock [data-id=explore]");
      await p.click('[data-act="curate"]');
      await p.click(".pairRow");
      await p.waitForSelector(".compareRows input");
      assert.equal(await p.locator(".compareRows input").count(), 1);
      assert.ok(await p.isDisabled("#discardSet"));
      await p.check(".compareRows input");
      assert.ok(await p.isEnabled("#discardSet"));
      await p.keyboard.press("Escape");
      await p.click('[data-act="smart"]');
      await p.waitForSelector(".personCard");
      await p.fill("#visualQuery", "选择备份文件夹");
      await p.click('[data-visual="ocr"]');
      await p.waitForSelector('[aria-label="打开 screen.png"]');
    }
    await remove(group.id, [extra]);
    assert.equal((await a.api("curation")).total, 0);
    assert.ok((await a.raw("/file/" + group.id)).ok);
    await a.api("restore", { id: extra });
    assert.equal((await a.api("curation")).total, 1);
    await a.api("visionClear");
    assert.equal((await a.api("visionStatus")).done, 0);
    assert.equal(
      (await a.api("list", { mode: "person", parent: id })).total,
      0,
    );
    await assert.rejects(a.api("list", { mode: "semantic", parent: "星空" }));
  },
);
