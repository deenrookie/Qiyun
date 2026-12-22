import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile, mkdtemp, rm } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { execFileSync } from "node:child_process";
import { server } from "./helpers.mjs";
import { chromium } from "playwright-core";
const python = process.env.QIYUN_PYTHON;
test(
  "实际 HEIC 与 DNG，动态片段，视频封面、转码和 Range 播放",
  { skip: !python },
  async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "qiyun-formats-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    execFileSync(python, ["tests/media-fixtures.py", dir]);
    const { url, client, password } = await server(t);
    const a = client(),
      other = client();
    await a.login();
    await a.api("createUser", { name: "other", password });
    await other.login("other");
    const ids = {};
    for (const name of [
      "cloud.heic",
      "raw.dng",
      "pair.jpg",
      "pair.mov",
      "motion.jpg",
    ]) {
      const buf = await readFile(join(dir, name)),
        id = (ids[name] = await a.upload(name, buf));
      assert.deepEqual(
        Buffer.from(
          await (await a.raw("/file/" + id + "?download")).arrayBuffer(),
        ),
        buf,
      );
    }
    const all = (await a.api("list", { mode: "timeline" })).items;
    assert.equal(all.length, 5);
    assert.equal(
      all.find((f) => f.name === "pair.jpg").motionId,
      ids["pair.mov"],
    );
    assert.ok(all.find((f) => f.name === "motion.jpg").meta.motion);
    const m = await a.raw("/media/" + ids["motion.jpg"] + "/motion");
    assert.deepEqual(
      Buffer.from(await m.arrayBuffer()),
      await readFile(join(dir, "pair.mov")),
    );
    for (const name of ["cloud.heic", "raw.dng", "pair.mov"]) {
      const id = ids[name];
      for (const path of [
        "/thumb/" + id,
        ...(name === "pair.mov" ? [] : ["/media/" + id + "/display"]),
      ]) {
        const result = await a.raw(path);
        assert.ok(result.ok, path + " " + name);
        assert.equal(result.headers.get("content-type"), "image/jpeg");
        assert.equal(
          Buffer.from(await result.arrayBuffer()).readUInt16BE(0),
          0xffd8,
        );
        assert.ok(!(await other.raw(path)).ok);
      }
    }
    const id = ids["pair.mov"];
    for (const quality of ["720", "1080"]) {
      await assert.rejects(other.api("prepareMedia", { id, quality }));
      let ready = false;
      for (let i = 0; i < 100 && !ready; i++) {
        ({ ready } = await a.api("prepareMedia", { id, quality }));
        if (!ready) await new Promise((r) => setTimeout(r, 180));
      }
      assert.ok(ready);
      const path = "/media/" + id + "/" + quality;
      const r = await a.raw(path, { headers: { Range: "bytes=0-15" } });
      assert.equal(r.status, 206);
      assert.equal(
        Buffer.from(await r.arrayBuffer()).toString("ascii", 4, 8),
        "ftyp",
      );
      assert.ok(!(await other.raw(path)).ok);
    }
    const browser = await chromium.launch({
      channel: "chrome",
      headless: true,
    });
    t.after(() => browser.close());
    const page = await browser.newPage({
      viewport: { width: 410, height: 815 },
    });
    page.setDefaultTimeout(7500);
    await page.goto(url);
    await page.fill("#signin [name=name]", "admin");
    await page.fill("#signin [name=password]", password);
    await page.click("#signin .primary");
    await page.click('[aria-label="打开 raw.dng"]');
    await page.waitForFunction(
      () => document.querySelector(".screen img")?.naturalWidth > 0,
    );
    await page.keyboard.press("Escape");
    await page.click('[aria-label="打开 motion.jpg"]');
    await page.click("#motionToggle");
    await page.waitForFunction(
      () => document.querySelector(".screen video")?.readyState >= 1,
    );
    await page.keyboard.press("Escape");
    await page.click('[aria-label="打开 pair.mov"]');
    await page.selectOption("#quality", "720");
    await page.waitForFunction(() => {
      let v = document.querySelector(".screen video");
      return v?.readyState >= 1 && v.currentSrc.includes("/720");
    });
    await a.api("trash", { id });
    assert.ok(!(await a.raw("/media/" + id + "/720")).ok);
  },
);
