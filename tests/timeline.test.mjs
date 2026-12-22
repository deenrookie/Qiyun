import { test } from "node:test";
import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import sharp from "sharp";
import piexif from "piexifjs";
import { server } from "./helpers.mjs";

test("时间轴跨越 200 张，定位月份、那年今日及所有位置遵守账号边界", async (t) => {
  const { url, client, password } = await server(t);
  const a = client(),
    b = client();
  await a.login();
  await a.api("createUser", { name: "family", password });
  await b.login("family");
  const jpg = await sharp({
    create: { width: 48, height: 33, channels: 3, background: "#619ba4" },
  })
    .jpeg()
    .toBuffer();
  const ids = [];
  for (let i = 0; i < 206; i++) {
    const gps = piexif.dump({
      GPS: {
        1: "N",
        2: [
          [i < 200 ? 32 : 18, 1],
          [30, 1],
          [0, 1],
        ],
        3: "E",
        4: [
          [120, 1],
          [15, 1],
          [0, 1],
        ],
      },
    });
    const picture = Buffer.from(
      piexif.insert(gps, jpg.toString("binary")),
      "binary",
    );
    ids.push(
      await a.upload(
        "test-" + i + ".jpg",
        Buffer.concat([picture, Buffer.from([i])]),
        {
          modified:
            Date.UTC(i < 200 ? 2024 : 2020, i < 200 ? 10 : 1, 20, 12, 0, 0) /
              1000 -
            i,
        },
      ),
    );
  }
  await a.api("share", { id: ids[0], on: true });
  const args = { mode: "image", today: "2026-02-20", utcMinutes: 480 };
  assert.equal((await b.api("calendar", args)).total, 0);
  const cal = await a.api("calendar", args);
  assert.deepEqual(
    cal.months.map((m) => [m.key, m.count, m.offset]),
    [
      ["2024-11", 200, 0],
      ["2020-02", 6, 200],
    ],
  );
  assert.equal(cal.today.count, 6);
  assert.equal((await a.api("list", { ...args, period: "today" })).total, 6);
  assert.equal((await b.api("list", { ...args, period: "today" })).total, 0);
  assert.equal(
    (await a.api("list", { ...args, period: "2024-11" })).total,
    200,
  );
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const page = await browser.newPage({
    viewport: { width: 1100, height: 775 },
  });
  const errors = [];
  page.on("pageerror", (e) => errors.push(e.message));
  page.setDefaultTimeout(10000);
  await page.goto(url);
  await page.fill("#signin [name=name]", "admin");
  await page.fill("#signin [name=password]", password);
  await page.click("#signin .primary");
  await page.waitForSelector(".timeRail input");
  await page.locator(".timeRail input").press("End");
  await page.waitForSelector('[data-day="2020-02-20"]');
  await page.waitForFunction(
    () => document.querySelectorAll(".item").length === 206,
  );
  await page.locator('[data-id="' + ids[199] + '"] .art').click();
  await page.waitForFunction(
    () => document.querySelector(".playerbar small")?.innerText === "200 / 206",
  );
  await page.click('[data-act="forward"]');
  await page.waitForFunction(
    () => document.querySelector(".playerbar small")?.innerText === "201 / 206",
  );
  await page.keyboard.press("Escape");
  await page.click('nav [data-id="explore"]');
  await page.click('[data-id="map"]');
  await page.waitForSelector(".pin");
  assert.deepEqual(await page.locator(".pin b").allTextContents(), [
    "200",
    "6",
  ]);
  await page.click('[data-id="memories"]');
  await page.click('[data-id="2020-02"]');
  await page.waitForSelector(".day");
  assert.equal(await page.locator(".item").count(), 6);
  assert.deepEqual(errors, []);
});
