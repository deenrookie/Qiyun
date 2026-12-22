import { test } from "node:test";
import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { server } from "./helpers.mjs";
import { execFileSync } from "node:child_process";
import ffmpeg from "ffmpeg-static";
import { unzipSync } from "fflate";
import { readFile, mkdir, mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
test("Chrome 登录、上传、图片预览、视频跳转、下载和手机布局", async (t) => {
  const { url, password } = await server(t);
  const tmp = await mkdtemp(join(tmpdir(), "qyweb-"));
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(async () => {
    await browser.close();
    await rm(tmp, { recursive: true, force: true, maxRetries: 3 });
  });
  await mkdir("screens", { recursive: true });
  const photo = join(tmp, "湖畔.png"),
    video = join(tmp, "测试.mp4");
  const page = await browser.newPage({
    viewport: { width: 1280, height: 800 },
  });
  const errors = [];
  page.on("pageerror", (e) => errors.push(e.message));
  page.setDefaultTimeout(8000);
  const shot = (name) => page.screenshot({ path: "screens/" + name + ".png" });
  await page.goto(url);
  await page.waitForSelector("#signin:visible");
  assert.equal(await page.locator(".qiyun-logo").count(), 3);
  await page
    .locator(".qiyun-logo")
    .evaluateAll((images) =>
      Promise.all(images.map((image) => image.decode())),
    );
  const favicon = await page.locator('link[rel="icon"]').getAttribute("href");
  const icon = await page.request.get(new URL(favicon, url).href);
  assert.equal(icon.headers()["content-type"], "image/x-icon");
  assert.deepEqual(await icon.body(), await readFile("web/favicon.ico"));
  const manifest = await (
    await page.request.get(url + "/site.webmanifest")
  ).json();
  for (const image of manifest.icons) {
    const file = await page.request.get(new URL(image.src, url).href);
    assert.equal(file.headers()["content-type"], "image/png");
    const png = await file.body();
    assert.equal(
      png.readUInt32BE(16) + "x" + png.readUInt32BE(20),
      image.sizes,
    );
  }
  assert.equal(manifest.theme_color, "#f9f5ed");
  assert.equal(manifest.background_color, manifest.theme_color);
  assert.equal(
    await page.locator('meta[name="theme-color"]').getAttribute("content"),
    manifest.theme_color,
  );
  for (const asset of ["symbol.png", "morning.png"]) {
    const response = await page.request.get(url + "/" + asset);
    assert.deepEqual(await response.body(), await readFile("web/" + asset));
  }
  const signIn = page.locator("#signin");
  assert.equal(await page.locator("#host").innerText(), new URL(url).host);
  assert.equal(await page.locator(".scene").isVisible(), false);
  assert.equal(await signIn.locator(".qiyun-logo").isVisible(), true);
  for (const [width, height] of [
    [320, 568],
    [360, 640],
    [390, 844],
    [667, 320],
    [1280, 800],
  ]) {
    await page.setViewportSize({ width, height });
    const box = await signIn.locator(".primary").boundingBox();
    assert.ok(Math.abs(box.x + box.width / 2 - width / 2) < 1);
    assert.ok(box.y >= 0 && box.y + box.height <= height);
    assert.equal(
      await page.evaluate(() => document.documentElement.scrollWidth),
      width,
    );
    assert.equal(await signIn.locator(".qiyun-logo").isVisible(), height > 410);
  }
  await shot("login");
  await page.setViewportSize({ width: 390, height: 844 });
  await shot("mobile-login");
  await page.setViewportSize({ width: 1280, height: 800 });
  await page.locator(".login-art").screenshot({ path: photo });
  // Stub both clipboard paths so the tests never overwrite a real clipboard.
  await page.evaluate(() =>
    Object.defineProperty(navigator, "clipboard", {
      configurable: true,
      value: {
        writeText: async (text) => {
          window.copied = text;
        },
      },
    }),
  );
  const copy = page.getByRole("button", { name: "复制服务器地址" });
  await copy.click();
  assert.equal(await page.evaluate(() => window.copied), url);
  await page.evaluate(() => {
    Object.defineProperty(navigator, "clipboard", { value: undefined });
    window.copied = "";
    document.execCommand = (action) => {
      window.copied = document.activeElement.value;
      return action === "copy";
    };
  });
  await copy.click();
  assert.equal(await page.evaluate(() => window.copied), url);
  const pass = signIn.locator('[name="password"]');
  await pass.fill("demo");
  await page.getByRole("button", { name: "显示密码" }).click();
  assert.equal(await pass.getAttribute("type"), "text");
  await page.getByRole("button", { name: "隐藏密码" }).click();
  assert.equal(await pass.getAttribute("type"), "password");
  await signIn.locator('[name="name"]').fill("admin");
  await page.route("**/api", (route) => route.abort(), { times: 1 });
  const submit = signIn.locator(".primary");
  const before = await submit.boundingBox();
  await pass.press("Enter");
  await page.waitForSelector(".login-server.offline");
  assert.match(await page.locator("#loginError").innerText(), /无法连接/);
  await pass.press("Enter");
  await page.waitForSelector(".login-server:not(.offline)");
  assert.ok(await page.locator("#loginError").innerText());
  assert.deepEqual(await submit.boundingBox(), before);
  assert.equal(await submit.isEnabled(), true);
  execFileSync(ffmpeg, [
    "-loglevel",
    "error",
    "-f",
    "lavfi",
    "-i",
    "testsrc2=size=320x180:rate=24",
    "-t",
    "6",
    "-pix_fmt",
    "yuv420p",
    "-c:v",
    "libx264",
    "-movflags",
    "+faststart",
    video,
  ]);
  await page.fill("#signin [name=name]", "admin");
  await page.fill("#signin [name=password]", password);
  await page.click("#signin .primary");
  await page.waitForSelector(".empty");
  await shot("empty");
  await page.click("nav [data-id=all]");
  await page.click("[data-act=mkdir]");
  await page.fill("#edit input", "手机备份");
  await page.click("#edit .primary");
  await page.waitForSelector(".folder.art");
  await page.setInputFiles("#pick", [
    { name: "湖畔.png", mimeType: "image/png", buffer: await readFile(photo) },
    { name: "测试.mp4", mimeType: "video/mp4", buffer: await readFile(video) },
    {
      name: "家庭清单.txt",
      mimeType: "text/plain",
      buffer: Buffer.from("hello"),
    },
  ]);
  await page.waitForFunction(
    () => document.querySelectorAll(".item").length === 4,
  );

  await page.waitForFunction(
    () => document.querySelector(".art img")?.naturalWidth > 0,
  );
  await shot("files");
  await page.click(".art.image");
  await page.waitForFunction(
    () => document.querySelector(".viewer img")?.naturalWidth > 0,
  );
  const promise = page.waitForEvent("download");
  await page.click(".player a");
  const dl = await promise;
  assert.equal(dl.suggestedFilename(), "湖畔.png");
  assert.deepEqual(await readFile(await dl.path()), await readFile(photo));
  await page.keyboard.press("Escape");
  await page.click(".art.video");
  await page.waitForSelector(
    "media-player[data-media-player] media-provider video",
  );
  await page.waitForFunction(
    () => document.querySelector(".viewer video")?.currentTime > 0,
  );
  await page.locator("media-play-button:visible").first().click();
  await page.waitForFunction(
    () => document.querySelector(".viewer video").paused,
  );
  await page.waitForSelector("media-player[data-paused] media-time-slider");
  await page.evaluate(
    () => (document.querySelector("media-player").currentTime = 4),
  );
  await page.waitForFunction(() => {
    let v = document.querySelector(".viewer video");
    return !v.seeking && v.currentTime >= 4;
  });
  await page
    .locator('media-play-button[aria-label="播放"]:visible')
    .first()
    .waitFor();
  await page.waitForTimeout(550);
  await shot("web-video");
  const full = page.locator("media-fullscreen-button:visible").first();
  await full.click();
  await page.waitForSelector("media-player[data-fullscreen]");
  await full.click();
  await page.waitForSelector("media-player:not([data-fullscreen])");
  await page
    .locator(
      "media-settings-menu-button:visible, .vds-settings-menu media-menu-button:visible",
    )
    .first()
    .click({ timeout: 3000 });
  await page
    .getByText("倍速", { exact: true })
    .first()
    .waitFor({ timeout: 3000 });
  await page.mouse.click(200, 160);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.locator("media-time-slider:visible").first().waitFor();
  await page.waitForTimeout(550);
  await shot("web-video-mobile");
  await page.locator(".player .head button").click();
  await page.waitForSelector("media-player", { state: "detached" });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.click("#dock [data-id=timeline]");
  await page.waitForSelector(".gallery");
  for (const width of [320, 700, 701, 390]) {
    await page.setViewportSize({ width, height: 844 });
    const host = width <= 700 ? "#quick" : "#filters";
    const tabs = page.locator(host + " [data-act=filter]");
    await tabs.first().waitFor();
    assert.equal(await tabs.count(), 3);
    if (width <= 700) {
      const box = await page.locator(host).boundingBox();
      assert.ok(Math.abs(box.x + box.width / 2 - width / 2) <= 1);
      assert.ok(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= innerWidth,
        ),
      );
    }
  }
  await shot("mobile-test");
  await page.waitForFunction(() =>
    document.querySelector(".gallery .play")?.textContent.includes("00:"),
  );
  const target = page.locator(".gallery .art.image").first();
  await target.click({ delay: 620 });
  await page.waitForSelector("#mass:visible");
  assert.equal(await page.locator(".chosen").count(), 1);
  assert.equal(await page.locator("dialog[open]").count(), 0);
  const raw = page.waitForEvent("download");
  await page.click("#mass [data-act=export]");
  const original = await raw;
  assert.equal(original.suggestedFilename(), "湖畔.png");
  assert.deepEqual(
    await readFile(await original.path()),
    await readFile(photo),
  );
  await target.click({ delay: 620 });
  await page.click(".gallery .art.video");
  assert.equal(await page.locator(".chosen").count(), 2);
  await shot("mobile-selection");
  const zipDownload = page.waitForEvent("download");
  await page.click("#mass [data-act=export]");
  const files = unzipSync(await readFile(await (await zipDownload).path()));
  assert.equal(Object.keys(files).length, 2);
  assert.deepEqual(
    Buffer.from(
      Object.entries(files).find(([name]) => name.endsWith("测试.mp4"))[1],
    ),
    await readFile(video),
  );
  assert.ok(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  );
  await page.click("[data-act=filter][data-id=image]");
  await page.waitForFunction(
    () => document.querySelectorAll(".item").length === 1,
  );
  await page.click(".more");
  await page.click("[data-act=star]");
  await page.waitForSelector(".flags .star");
  await page.click("#dock [data-id=vault]");
  await page.click(".vaultGrid [data-id=star]");
  await page.waitForSelector(".art.image");
  assert.deepEqual(errors, []);
});
