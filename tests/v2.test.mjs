import { test } from "node:test";
import assert from "node:assert/strict";
import { server } from "./helpers.mjs";
import { readFile, mkdtemp, rm, readdir } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { chromium } from "playwright-core";
import { unzipSync } from "fflate";

test("相册关联、数据隔离、标签搜索与加密副本读取权限", async (t) => {
  const { client, password } = await server(t),
    a = client(),
    b = client();
  await a.login();
  await a.api("createUser", { name: "family", password });
  await b.login("family");
  const img = await readFile("web/cover.jpg");
  const key = await a.upload("雪山.jpg", img, { modified: 1577880000 });
  const v = { id: (await a.api("newAlbum", { name: "假期" })).id, ids: [key] };
  await a.api("collect", v);
  await assert.rejects(b.api("collect", v));
  assert.equal((await b.api("list", { mode: "album", parent: v.id })).total, 0);
  assert.equal((await a.api("list", { mode: "album", parent: v.id })).total, 1);
  await a.api("annotate", { ids: [key], name: "高原" });
  const entry = (await a.api("list", { mode: "search", search: "高原" }))
    .items[0];
  assert.equal(entry.meta.width, 850);
  await a.api("deleteAlbum", { id: v.id });
  assert.equal((await a.api("list", { mode: "timeline" })).total, 1);
  await assert.rejects(a.api("makeLink", { id: key }));
  const id = await a.upload("密封包.qyv", Buffer.from("QYL1-test"), {
    sealed: true,
  });
  const read = (token) =>
    b.raw("/redeem", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ token }),
    });
  const link = await a.api("makeLink", { id, burn: true });
  const results = await Promise.all([read(link.token), read(link.token)]);
  assert.deepEqual(results.map((x) => x.status).sort(), [200, 400]);
  const second = await a.api("makeLink", { id });
  await a.api("unlink", { id: (await a.api("summary")).links[0].id });
  assert.equal((await read(second.token)).ok, false);
  await assert.rejects(b.api("ops"));
  await assert.rejects(b.api("poolTest", { id: "local" }));
  assert.equal((await a.api("scrub")).bad, 0);
  assert.equal((await a.api("ops")).members.length, 2);
});
test("存储池分流、重启和清理", async (t) => {
  const extra = await mkdtemp(join(tmpdir(), "qy-pool-"));
  t.after(async () =>
    rm(extra, { recursive: true, force: true, maxRetries: 3 }),
  );
  const { client, restart } = await server(t, {
    QIYUN_POOLS: JSON.stringify({ nas: extra }),
  });
  const a = client();
  await a.login();
  const id = await a.upload("first.txt", "111");
  await a.api("poolDefault", { id: "nas" });
  const id2 = await a.upload("second.txt", "222");
  assert.deepEqual(await readdir(join(extra, "qiyun-files", "admin")), [
    "second.txt",
  ]);
  await restart();
  assert.equal(await (await a.raw("/file/" + id)).text(), "111");
  assert.equal(await (await a.raw("/file/" + id2)).text(), "222");
  await a.api("trash", { id: id2 });
  await a.api("purge", { id: id2 });
  assert.deepEqual(await readdir(join(extra, "qiyun-files", "admin")), []);
});
test("浏览器创建相册、加密与解密、后台与手机相册", async (t) => {
  const { url, password, client } = await server(t);
  const a = client();
  await a.login();
  // Keep the multi-select and GPS cases reproducible on a fresh clone.
  const samples = [
    "web/cover.jpg",
    "docs/showcase/timeline-zh.jpg",
    "docs/showcase/edit-zh.jpg",
    "docs/showcase/explore-zh.jpg",
  ];
  const ids = [];
  for (const [i, file] of samples.entries()) {
    let buf = await readFile(file);
    if (!i) {
      const piexif = (await import("piexifjs")).default;
      buf = Buffer.from(
        piexif.insert(
          piexif.dump({
            GPS: {
              1: "N",
              2: [
                [35, 1],
                [30, 1],
                [0, 1],
              ],
              3: "E",
              4: [
                [139, 1],
                [15, 1],
                [0, 1],
              ],
            },
          }),
          buf.toString("binary"),
        ),
        "binary",
      );
    }
    ids.push(
      await a.upload("旅行 " + (i + 1) + ".jpg", buf, {
        modified: (Date.now() / 1000) | 0,
      }),
    );
  }
  const album = (await a.api("newAlbum", { name: "山海之间" })).id;
  await a.api("collect", { id: album, ids: ids.slice(0, 4) });
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const p = await browser.newPage({ viewport: { width: 1440, height: 920 } });
  const errs = [];
  p.on("pageerror", (e) => errs.push(e.message));
  p.setDefaultTimeout(5500);
  const shot = (name) => p.screenshot({ path: "screens/" + name + ".png" });
  const go = (selector) => p.locator(selector).first().click();
  await p.goto(url);
  await p.fill("[name=name]", "admin");
  await p.fill("[name=password]", password);
  await go("#signin .primary");
  await p.waitForFunction(
    () =>
      document.querySelectorAll(".gallery img").length > 0 &&
      Array.from(document.querySelectorAll(".gallery img")).every(
        (x) => x.complete || x.getBoundingClientRect().top > innerHeight,
      ),
  );
  await p.mouse.move(1, 1);
  await shot("timeline");
  await p.setViewportSize({ width: 390, height: 844 });
  await p.waitForSelector(".gallery img");
  await shot("mobile");
  const touchSession = await p.context().newCDPSession(p);
  const origin = await p.locator(".gallery .item .art").first().boundingBox();
  const touchAt = (type, dy = 0) =>
    touchSession.send("Input.dispatchTouchEvent", {
      type,
      touchPoints:
        type === "touchEnd"
          ? []
          : [{ x: origin.x + 45, y: origin.y + 40 + dy }],
    });
  await touchAt("touchStart");
  await touchAt("touchMove", -45);
  await p.waitForTimeout(530);
  await touchAt("touchEnd");
  assert.equal(await p.locator(".item.chosen").count(), 0);
  await p.evaluate(() => window.scrollTo(0, 0));
  await p.waitForTimeout(220);
  await touchAt("touchStart");
  await p.waitForTimeout(580);
  await touchAt("touchEnd");
  await p.waitForSelector(".item.chosen");
  await p.locator(".gallery .item .art").nth(1).click();
  assert.equal(await p.locator(".item.chosen").count(), 2);
  await p.waitForTimeout(240);
  await shot("mobile-multiselect");
  await go("#mass [data-act=selectMode]");
  await touchSession.detach();
  await p
    .locator(".gallery .item")
    .first()
    .evaluate((item) => {
      function touch(name, x) {
        const e = new Event(name, { bubbles: true, cancelable: true });
        Object.assign(e, {
          touches: [
            { clientX: 10, clientY: 200 },
            { clientX: x, clientY: 200 },
          ],
        });
        item.dispatchEvent(e);
      }
      touch("touchstart", 210);
      touch("touchmove", 105);
      if (!item.closest(".grid")) throw Error("双指收拢未切换到网格");
      touch("touchstart", 105);
      touch("touchmove", 210);
      if (!item.closest(".flow")) throw Error("双指展开未恢复瀑布流");
    });
  await go("#dock [data-id=vault]");
  await p.waitForSelector(".vaultStats");
  await shot("mobile-vault");
  await go("#dock [data-id=explore]");
  await go("[data-id=map]");
  await p.waitForSelector(".map .pin");
  await go("button.line[data-act=pin]");
  await p.waitForSelector("#atPlace img");
  assert.ok((await p.locator(".map .pin").first().boundingBox()).width < 65);
  await shot("map");
  await go("#dock [data-id=timeline]");
  await p.setViewportSize({ width: 1440, height: 920 });
  await go("[data-act=selectMode]");
  await go(".tick");
  await go("#mass [data-act=batchAlbum]");
  await go("[data-act=newCollect]");
  await p.fill("#edit input", "旅行");
  await go("#edit .primary");
  await p.waitForSelector('nav [data-act=album]:has-text("旅行")', {
    state: "attached",
  });
  await go("[data-act=selectMode]");
  await go(".tick");
  await go("#mass [data-act=makeLink]");
  await go("#generate");
  const link = await p.inputValue("#linkValue");
  const guest = await browser.newPage();
  guest.setDefaultTimeout(5000);
  await guest.goto(link);
  const download = guest.waitForEvent("download");
  await guest.click("#read");
  const zip = unzipSync(await readFile(await (await download).path()));
  assert.equal(Object.keys(zip).length, 1);
  await p.keyboard.press("Escape");
  await go("nav [data-id=sealed]");
  await p.waitForSelector("#actions [data-act=private]");
  await p.setInputFiles("#privatePick", [
    {
      name: "secret.txt",
      mimeType: "text/plain",
      buffer: Buffer.from("qiyun-private-test"),
    },
  ]);
  await p.fill("[name=pass]", password);
  await p.fill("[name=repeat]", password);
  await go("#edit .primary");
  await go('article:has-text("私密-") .more');
  await go("[data-act=unlock]");
  await p.fill("#edit input", password);
  const dl = p.waitForEvent("download");
  await go("#edit .primary");
  assert.equal(
    Buffer.from(
      Object.values(unzipSync(await readFile(await (await dl).path())))[0],
    ).toString(),
    "qiyun-private-test",
  );
  await go("#space [data-id=ops]");
  await p.waitForSelector(".metrics");
  await p.waitForSelector("#toast", { state: "hidden" });
  await shot("operations");
  await go("[data-id=pools]");
  await go("[data-act=rescan]");
  await p.getByText("重新扫描完成", { exact: true }).waitFor();
  await p.keyboard.press("Escape");
  await go("[data-id=events]");
  await go("[data-act=event]");
  await p.waitForSelector("pre");
  await p.keyboard.press("Escape");
  await p.keyboard.press("Control+k");
  await p.waitForSelector("#cmd");
  assert.deepEqual(errs, []);
});

test("EXIF 定位、相机与时间索引", async (t) => {
  const piexif = (await import("piexifjs")).default;
  const file = await readFile("web/cover.jpg");
  const bytes = piexif.dump({
    "0th": { 272: "QIYUN CAMERA" },
    Exif: { 36867: "2024:05:12 15:21:58" },
    GPS: {
      1: "N",
      2: [
        [35, 1],
        [30, 1],
        [0, 1],
      ],
      3: "E",
      4: [
        [139, 1],
        [15, 1],
        [0, 1],
      ],
    },
  });
  const img = Buffer.from(
    piexif.insert(bytes, file.toString("binary")),
    "binary",
  );
  const { client } = await server(t),
    a = client();
  await a.login();
  await a.upload("footprint.jpg", img);
  const data = await a.api("list", { mode: "located" });
  const item = data.items[0];
  assert.equal(item?.meta?.lat, 35.5);
  assert.equal(item.meta.lon, 139.25);
  assert.equal(new Date(item.shot * 1000).getFullYear(), 2024);
  assert.match(item.meta.camera, /QIYUN CAMERA/);
});
test(
  "1.0 数据目录保留账号与对象",
  { skip: !process.env.OLD_SERVER },
  async (t) => {
    const old = process.env.SERVER || "target/release/qiyun";
    process.env.SERVER = process.env.OLD_SERVER;
    const { client, restart, stop, data } = await server(t);
    process.env.SERVER = old;
    const a = client();
    await a.login();
    const id = await a.upload("旧版.txt", "legacy");
    await stop();
    const { spawnSync } = await import("node:child_process");
    const { rename } = await import("node:fs/promises");
    const prev = data + "-legacy";
    await rename(data, prev);
    t.after(() => rm(prev, { recursive: true, force: true }));
    const migration = spawnSync(old, ["--migrate-to", data], {
      env: { ...process.env, QIYUN_DATA: prev, QIYUN_POOLS: "{}" },
      encoding: "utf8",
      timeout: 12000,
    });
    assert.equal(migration.status, 0, migration.stderr);
    assert.equal(
      await readFile(join(data, "admin", "旧版.txt"), "utf8"),
      "legacy",
    );
    await restart();
    assert.equal(await (await a.raw("/file/" + id)).text(), "legacy");
    assert.equal((await a.api("summary")).albums.length, 0);
    assert.ok((await a.api("ops")).members.length);
  },
);
