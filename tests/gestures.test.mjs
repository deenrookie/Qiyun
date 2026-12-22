import { test } from "node:test";
import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { readFile } from "node:fs/promises";
import { server } from "./helpers.mjs";

test("大图四向滑动、取消、缩放和切页动效", async (t) => {
  const { url, password, client } = await server(t);
  const api = client();
  await api.login();
  for (let i = 0; i < 4; i++) {
    await api.upload(
      "test-" + i + ".jpg",
      Buffer.concat([await readFile("web/cover.jpg"), Buffer.from([i])]),
    );
  }
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const p = await browser.newPage({
    viewport: { width: 390, height: 844 },
    hasTouch: true,
  });
  const errors = [];
  p.on("pageerror", (e) => errors.push(e.message));
  p.setDefaultTimeout(5000);
  await p.goto(url);
  await p.fill("#signin [name=name]", "admin");
  await p.fill("#signin [name=password]", password);
  await p.click("#signin .primary");
  await p.locator(".gallery .art").first().click();
  const cdp = await p.context().newCDPSession(p);
  const touch = (type, x, y) =>
    cdp.send("Input.dispatchTouchEvent", {
      type,
      touchPoints: x ? [{ x, y }] : [],
    });
  const check = async (n) => {
    await p.waitForFunction(
      (n) =>
        document.querySelector(".playerbar small")?.innerText === n + " / 4",
      n,
    );
    await p.waitForFunction(
      () =>
        document.querySelector(".screen img:not(.slide-preview)")
          ?.naturalWidth > 0,
    );
    assert.equal(await p.locator("dialog[open].player").count(), 1);
  };
  async function swipe(dx, dy, n, cancel = false) {
    await touch("touchStart", 190, 420);
    await touch("touchMove", 190 + dx / 2, 420 + dy / 2);
    await touch("touchMove", 190 + dx, 420 + dy);
    await touch(cancel ? "touchCancel" : "touchEnd");
    await check(n);
  }
  await check(1);
  await swipe(4, -220, 2);
  await swipe(-135, 5, 3);
  await swipe(-5, 174, 2);
  await swipe(146, 7, 1);
  await swipe(-10, 11, 1);
  await swipe(0, -170, 1, true);
  await p.click('.playerbar [data-act="zoom"]');
  await swipe(2, -201, 1);
  await p.click('.playerbar [data-act="zoom"]');
  await swipe(0, 199, 4);
  await p.keyboard.press("ArrowRight");
  await check(1);
  await p.setViewportSize({ width: 1280, height: 800 });
  for (const [dx, dy, n] of [
    [0, -173, 2],
    [-190, 0, 3],
    [0, 190, 2],
    [161, 0, 1],
  ]) {
    await p.mouse.move(630, 422);
    await p.mouse.down();
    await p.mouse.move(630 + dx, 422 + dy, { steps: 4 });
    await p.mouse.up();
    await check(n);
  }
  await p.waitForFunction(() => !document.querySelector(".slide-preview"));
  await p.keyboard.press("Escape");
  await p.evaluate(() => {
    window.moves = [];
    const animate = Element.prototype.animate;
    Element.prototype.animate = function (...args) {
      if (this.matches(".wrap")) window.moves.push(document.body.dataset.page);
      return animate.apply(this, args);
    };
  });
  await p.click('nav [data-id="explore"]');
  await p.waitForSelector(".memories");
  assert.deepEqual(await p.evaluate(() => window.moves), ["explore"]);
  await p.emulateMedia({ reducedMotion: "reduce" });
  await p.click('nav [data-id="timeline"]');
  await p.waitForSelector(".gallery .art");
  assert.deepEqual(await p.evaluate(() => window.moves), ["explore"]);
  await p.locator(".gallery .art").first().click();
  await swipe(0, -166, 2);
  assert.equal(
    await p.locator(".screen img").evaluate((el) => el.getAnimations().length),
    0,
  );
  assert.deepEqual(errors, []);
});
