import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { chromium } from "playwright-core";
import { server } from "./helpers.mjs";
test("家庭成员、投稿撤回、留言、外链快照和原件权限", async (t) => {
  const { url, client, password } = await server(t);
  const owner = client(),
    guest = client(),
    other = client();
  await owner.login();
  await owner.api("createUser", { name: "kid", password });
  await owner.api("createUser", { name: "other", password });
  await guest.login("kid");
  await other.login("other");
  const image = await readFile("web/cover.jpg");
  const photo = await owner.upload("first.jpg", image);
  const more = await owner.upload("later.jpg", image);
  const doc = await owner.upload("private.txt", Buffer.from("doc"));
  const upload = await guest.upload("guest.jpg", image);
  const { id } = await owner.api("newAlbum", { name: "一家人" });
  const set = (role) => owner.api("albumRole", { id, name: "kid", role });
  const list = async (c) =>
    (await c.api("list", { mode: "album", parent: id })).items;
  const collect = () => guest.api("collect", { id, ids: [upload] });
  await owner.api("collect", { id, ids: [photo, doc] });
  await owner.api("annotate", { ids: [photo], name: "私密备注" });
  assert.equal((await list(guest)).length, 0);
  await set("viewer");
  const allowed = await list(guest);
  assert.deepEqual(
    allowed.map((f) => f.id),
    [photo],
  );
  assert.equal(allowed[0].note, null);
  assert.ok(!(await guest.raw("/file/" + doc)).ok);
  assert.ok((await guest.raw("/file/" + photo)).ok);
  assert.ok(!(await other.raw("/thumb/" + photo)).ok);
  await assert.rejects(collect());
  await assert.rejects(guest.api("albumNote", { id, body: "no" }));
  await set("editor");
  await collect();
  await guest.api("albumNote", { id, body: "这天好开心" });
  assert.equal(
    (await owner.api("albumInfo", { id })).notes[0].body,
    "这天好开心",
  );
  await assert.rejects(
    guest.api("albumRole", { id, name: "other", role: "editor" }),
  );
  await assert.rejects(guest.api("trash", { id: photo }));
  await assert.rejects(guest.api("albumLink", { id }));
  assert.ok((await owner.raw("/file/" + upload)).ok);
  assert.ok(!(await other.raw("/file/" + upload)).ok);
  const link = await owner.api("albumLink", { id, hours: 1 });
  const base = url + "/guest/" + link.token;
  await owner.api("collect", { id, ids: [more] });
  const info = await (await fetch(base + "/index")).json();
  assert.deepEqual(info.items, [
    { id: photo, name: "first.jpg", kind: "image" },
  ]);
  assert.ok(!(await fetch(base + "/file/" + upload)).ok);
  assert.ok(!(await fetch(base + "/file/" + more)).ok);
  assert.equal(
    (await fetch(base + "/file/" + photo, { headers: { Range: "bytes=3-8" } }))
      .status,
    206,
  );
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  page.setDefaultTimeout(6000);
  await page.goto(base);
  await page.click("section button");
  await page.waitForFunction(
    () => document.querySelector("dialog img")?.naturalWidth > 0,
  );
  await owner.api("revokeAlbumLink", { id, link: link.id });
  assert.ok(!(await fetch(base + "/index")).ok);
  assert.ok(!(await fetch(base + "/thumb/" + photo)).ok);
  const second = await owner.api("albumLink", { id });
  await owner.api("uncollect", { id, ids: [photo] });
  await owner.api("collect", { id, ids: [photo] });
  assert.ok(
    !(await fetch(url + "/guest/" + second.token + "/file/" + photo)).ok,
  );
  await owner.api("trash", { id: more });
  await owner.api("restore", { id: more });
  assert.equal(
    (await (await fetch(url + "/guest/" + second.token + "/index")).json())
      .items.length,
    0,
  );
  await set("");
  assert.equal((await list(guest)).length, 0);
  assert.ok(!(await guest.raw("/file/" + photo)).ok);
  assert.ok(!(await owner.raw("/file/" + upload)).ok);
  assert.ok((await guest.raw("/file/" + upload)).ok);
  await page.goto(url);
  await page.fill("#signin [name=name]", "admin");
  await page.fill("#signin [name=password]", password);
  await page.click("#signin .primary");
  await page.click("#dock [data-id=vault]");
  await page.click(".vaultGrid [data-id=albums]");
  await page.click(".books [data-act=album]");
  await page.click("[data-act=familyPanel]");
  await page.selectOption('[aria-label="kid 的相册权限"]', "editor");
  await page.waitForFunction(
    () =>
      document.querySelector("[data-member]")?.value === "editor" &&
      !document.querySelector("[data-member]")?.disabled,
  );
  await page.click("#publishAlbum");
  await page.waitForSelector("#linkValue");
  assert.match(await page.inputValue("#linkValue"), /guest\/[0-9a-f]{64}$/);
});
