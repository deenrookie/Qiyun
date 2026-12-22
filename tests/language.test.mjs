import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium } from "playwright-core";
import { server } from "./helpers.mjs";

test("English/中文 · login, session, shared album, protected names and admin", async (t) => {
  const { url, client, password } = await server(t, { QIYUN_LANG: "en" });
  const a = client();
  await a.login();
  const photo = await a.upload("照片.jpg", await readFile("web/cover.jpg"));
  const { id } = await a.api("newAlbum", { name: "个人收藏" });
  await a.api("collect", { id, ids: [photo] });
  const { token } = await a.api("albumLink", { id, hours: 1 });
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const p = await browser.newPage({ viewport: { width: 375, height: 812 } });
  p.setDefaultTimeout(9000);
  const errors = [];
  p.on("pageerror", (e) => errors.push(e.message));
  await p.goto(url);
  await p.waitForSelector("#login:not([hidden])");
  assert.equal(
    await p.getAttribute("#signin [name=password]", "placeholder"),
    "密码",
  );
  await p.click("#login [data-language]");
  await p.waitForSelector("html[lang=en-US] #login:not([hidden])");
  assert.equal(
    await p.getAttribute("#signin [name=password]", "placeholder"),
    "Password",
  );
  assert.equal(
    await p.getAttribute("#signin [name=name]", "placeholder"),
    "Username",
  );
  await p.screenshot({ path: "screens/web-422-login.png" });
  await p.fill("#signin [name=name]", "admin");
  await p.fill("#signin [name=password]", "Dummy-Wrong-password");
  await p.click("#signin .primary");
  await p.waitForFunction(() =>
    document.querySelector("#loginError").textContent.includes("Incorrect"),
  );
  await p.fill("#signin [name=password]", password);
  await p.click("#signin .primary");
  await p.waitForSelector('[aria-label="Open 照片.jpg"]');
  await p.waitForFunction(
    () => document.querySelector(".day img")?.naturalWidth > 0,
  );
  assert.match(await p.innerText(".dateRow"), /1 item\b/);
  await p.waitForTimeout(430);
  await p.screenshot({ path: "screens/web-422-gallery.png" });
  await p.click("#dock [data-id=explore]");
  await p.waitForSelector("[data-story]");
  assert.match(await p.textContent(".storyShelf"), /in review/);
  await p.click("#dock [data-id=vault]");
  await p.click(".vaultGrid [data-id=albums]");
  await p.waitForSelector(".books");
  assert.ok((await p.textContent(".books")).includes("个人收藏"));
  await p.setViewportSize({ width: 1280, height: 880 });
  await p.click("#space [data-id=ops]");
  await p.waitForSelector(".opsGrid");
  await p.waitForTimeout(550);
  assert.ok(
    !(await p.innerText("#files")).match(/[\u4e00-\u9fff]/),
    await p.innerText("#files"),
  );
  await p.screenshot({ path: "screens/web-422-admin.png" });
  await p.click("#profile");
  await p.click("[data-act=language]");
  await p.waitForSelector('html[lang=zh-CN] [aria-label="打开 照片.jpg"]');
  await p.goto(url + "/guest/" + token);
  await p.waitForSelector("section button");
  await p.click("[data-language]");
  await p.waitForSelector("html[lang=en-US] section button");
  assert.equal(await p.textContent("h1"), "个人收藏");
  assert.match(await p.textContent("p"), /Read only/);
  assert.deepEqual(errors, []);
});
