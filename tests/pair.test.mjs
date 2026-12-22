import { test } from "node:test";
import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { join } from "node:path";
import { chromium } from "playwright-core";
import sharp from "sharp";
import jsQR from "jsqr";
import { server } from "./helpers.mjs";

const base = "http://192.168.1.18:8787";
function readCode(grant) {
  const n = Math.sqrt(grant.modules.length),
    width = (n + 8) * 6;
  const rgba = new Uint8ClampedArray(width * width * 4).fill(255);
  for (let y = 0; y < n * 6; y++)
    for (let x = 0; x < n * 6; x++) {
      if (grant.modules[Math.floor(y / 6) * n + Math.floor(x / 6)] === "1") {
        const i = ((y + 24) * width + (x + 24)) * 4;
        rgba.fill(0, i, i + 3);
      }
    }
  const decoded = jsQR(rgba, width, width);
  assert.ok(decoded);
  const [version, origin, code] = decoded.data.split("|");
  assert.equal(version, "QY1");
  assert.equal(origin, base);
  assert.match(code, /^[a-f0-9]{64}$/);
  return code;
}

test("配对码只能使用一次，支持并发、过期、替换、注销和设备吊销", async (t) => {
  let db;
  t.after(() => db?.close());
  const { client, data, password } = await server(t);
  const admin = client(),
    phone = client();
  await admin.login();
  const create = () => admin.api("pairCreate", { server: base });
  const claim = (code) => phone.api("pairLogin", { code, device: "家庭手机" });
  await assert.rejects(phone.api("pairCreate", { server: base }));
  for (const server of [
    "http://example.org",
    "https://host/path",
    "https://user:pass@example.net",
    "file:///bad",
  ])
    await assert.rejects(admin.api("pairCreate", { server }));
  const ticket = await create(),
    token = readCode(ticket);
  assert.equal(ticket.ttl, 300);
  db = new DatabaseSync(join(data, ".qiyun", "index.db"));

  const row = db.prepare("SELECT * FROM pairings").get();
  assert.notEqual(row.digest, token);
  assert.ok(!JSON.stringify(await admin.api("ops")).includes(token));
  assert.ok(!JSON.stringify(await admin.api("pairPending")).includes(token));
  const results = await Promise.allSettled([claim(token), claim(token)]);
  assert.equal(results.filter((x) => x.status === "fulfilled").length, 1);
  const key = results.find((x) => x.status === "fulfilled").value.token;
  const me = async () =>
    phone.raw("/api", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: "Bearer " + key,
      },
      body: JSON.stringify({ action: "me" }),
    });
  assert.equal((await (await me()).json()).name, "admin");
  const sid = (await admin.api("sessions")).find(
    (s) => s.name === "家庭手机",
  ).id;
  await admin.api("evict", { session: sid });
  assert.equal((await me()).status, 401);
  await assert.rejects(claim(token), /配对码/);
  const before = await create(),
    next = await create();
  await assert.rejects(claim(readCode(before)), /配对码/);
  await admin.api("pairCancel", { id: next.id });
  await assert.rejects(claim(readCode(next)), /配对码/);
  const expired = await create();
  db.prepare("UPDATE pairings SET expires=0").run();
  await assert.rejects(claim(readCode(expired)), /配对码/);
  const old = await create();
  await admin.api("password", { old: password, password: password + "x" });
  await assert.rejects(claim(readCode(old)), /配对码/);
  const last = await create();
  await admin.api("logout");
  await assert.rejects(claim(readCode(last)), /配对码/);
});

test("家人扫码创建独立账号，普通成员不能签发他人授权", async (t) => {
  const { client, password } = await server(t);
  const admin = client(),
    other = client(),
    device = client();
  await admin.login();
  await admin.api("createUser", { name: "existing", password });
  await other.login("existing");
  const invite = (invite) => admin.api("pairCreate", { server: base, invite });
  await assert.rejects(
    other.api("pairCreate", { server: base, invite: "admin" }),
  );
  await assert.rejects(invite("existing"));
  await assert.rejects(invite("admin"));
  await assert.rejects(invite(""));
  const first = await invite("长辈");
  assert.equal((await admin.api("ops")).members.length, 2);
  assert.deepEqual(await other.api("pairPending"), []);
  await other.api("pairCancel", { id: first.id });
  const claim = async (ticket) =>
    device.api("pairLogin", {
      code: readCode(ticket),
      device: "新设备",
      name: "admin",
    });
  const result = await claim(first);
  assert.equal(result.name, "长辈");
  const members = (await admin.api("ops")).members;
  assert.equal(members.length, 3);
  assert.equal(members.find((x) => x.name === "长辈").admin, 0);
  await assert.rejects(invite("长辈"));
  assert.equal(
    (
      await claim(
        await admin.api("pairCreate", {
          server: base,
          invite: "长辈",
          reuse: true,
        }),
      )
    ).name,
    "长辈",
  );
  const conflict = await invite("conflict");
  await admin.api("createUser", { name: "conflict", password });
  await assert.rejects(claim(conflict));
});

test("网页首次配置、后台配对码、邀请与撤销", async (t) => {
  const { client, url, password } = await server(t);
  const browser = await chromium.launch({
    channel: "chrome",
    args: [
      "--no-proxy-server",
      "--host-resolver-rules=MAP qiyun.local 127.0.0.1",
    ],
  });
  t.after(() => browser.close());
  const page = await browser.newPage({
    viewport: { width: 1280, height: 820 },
  });
  page.setDefaultTimeout(7500);
  const errors = [];
  page.on("pageerror", (e) => errors.push(e.message));
  await page.goto(url.replace("127.0.0.1", "qiyun.local"));
  await page.fill("#signin [name=name]", "admin");
  await page.fill("#signin [name=password]", password);
  await page.click("#signin .primary");
  const canvas = page.locator(".pairCode canvas");
  const qr = async () => {
    const { data, info } = await sharp(await canvas.screenshot())
      .ensureAlpha()
      .raw()
      .toBuffer({ resolveWithObject: true });
    const read = jsQR(new Uint8ClampedArray(data), info.width, info.height);
    assert.ok(read);
    const [tag, origin, code] = read.data.split("|");
    assert.equal(tag, "QY1");
    assert.equal(origin, new URL(page.url()).origin);
    return code;
  };
  const first = await qr();
  const device = client();
  await page.click(".pairCode [data-act=pairCancel]");
  await page.waitForSelector("dialog[open]", { state: "hidden" });
  await assert.rejects(
    device.api("pairLogin", { code: first, device: "test" }),
  );
  await page.click("#space [data-id=ops]");
  await page.click("[data-act=panel][data-id=devices]");
  await page.click(".pairing [data-act=invite]");
  await page.fill("#inviteFamily [name=invite]", "家人");
  await page.click("#inviteFamily .primary");
  const code = await qr();
  await page.waitForSelector("#toast", { state: "hidden" });
  // This disposable test grant is consumed below and its server is then destroyed.
  await page.screenshot({ path: "screens/pair-qr.png" });
  const login = await device.api("pairLogin", { code, device: "客厅手机" });
  assert.equal(login.name, "家人");
  await page.waitForSelector(".pairCode canvas:visible", { state: "hidden" });
  await page.getByText("已登录 · 客厅手机").waitFor();
  await page.click(".pairCode .foot button");
  await page.getByText("家人 · 客厅手机").waitFor();
  await page.waitForSelector("#toast", { state: "hidden" });
  await page.screenshot({ path: "screens/pair-devices.png" });
  await page.click(".pairing [data-act=pairSelf]");
  await canvas.waitFor();
  await page.setViewportSize({ width: 360, height: 720 });
  assert.ok(
    await page.evaluate(
      () =>
        document.querySelector("dialog").scrollWidth <=
        document.querySelector("dialog").clientWidth,
    ),
  );
  await page.click(".pairCode [data-act=pairCancel]");
  assert.deepEqual(errors, []);
});
