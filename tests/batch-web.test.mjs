import { test } from "node:test";
import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { server } from "./helpers.mjs";

test("Web batch: mixed queue, lost reply, retry, old-server negotiation", async (t) => {
  const s = await server(t, { QIYUN_PROFILE: "router" });
  const c = s.client();
  await c.login();
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const page = await browser.newPage();
  page.setDefaultTimeout(12000);
  const errors = [];
  page.on("pageerror", (e) => errors.push(e.message));
  let batches = 0,
    chunks = 0,
    lose = false,
    legacy = false;
  await page.route("**/batch", async (r) => {
    batches++;
    if (lose) {
      lose = false;
      const response = await r.fetch();
      assert.ok(response.ok());
      return r.abort();
    }
    return r.continue();
  });
  page.on("request", (r) => {
    if (r.url().includes("/chunk/")) chunks++;
  });
  await page.route("**/api", async (r) => {
    if (legacy && r.request().postDataJSON().action === "me") {
      const response = await r.fetch();
      const json = await response.json();
      delete json.batchV1;
      return r.fulfill({ response, json });
    }
    return r.continue();
  });
  await page.goto(s.url);
  await page.fill("#signin [name=name]", "admin");
  await page.fill("#signin [name=password]", s.password);
  await page.click("#signin .primary");
  await page.waitForSelector("#home:visible");
  await page.waitForSelector("#queue .dot");
  const make = (i) => ({
    name: "批量" + i + ".txt",
    mimeType: "text/plain",
    buffer: Buffer.from("text" + i),
  });
  const idle = () =>
    page.waitForFunction(
      () =>
        document.querySelector("#jobsDock").hidden &&
        !document.querySelector("#queue .moving"),
    );
  await page.setInputFiles("#pick", [
    ...Array.from({ length: 36 }, (_, i) => make(i)),
    { name: "movie.mp4", mimeType: "video/mp4", buffer: Buffer.from("video") },
    ...[37, 38].map(make),
  ]);
  await idle();
  assert.equal(batches, 3);
  assert.equal(chunks, 1);
  const total = async () => (await c.api("list", { mode: "search" })).total;
  assert.equal(await total(), 39);
  lose = true;
  await page.setInputFiles("#pick", [make(39), make(40)]);
  await page.waitForSelector("#queue .bad", { state: "attached" });
  await idle();
  assert.equal(await total(), 41);
  await page.locator("#queue").evaluate((e) => e.click());
  await page.locator('#jobs [data-act="retry"]').first().click();
  await idle();
  await page.waitForSelector('#jobs [data-act="retry"]', { state: "detached" });
  assert.equal(batches, 5);
  assert.equal(await total(), 41);
  legacy = true;
  await page.reload();
  await page.waitForSelector("#queue .dot");
  await page.setInputFiles("#pick", [make(41), make(42)]);
  await idle();
  assert.equal(batches, 5);
  assert.equal(chunks, 3);
  assert.equal(await total(), 43);
  assert.deepEqual(errors, []);
});
