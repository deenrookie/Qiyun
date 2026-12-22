import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { server } from "./helpers.mjs";
test("成员隔离、分享、回收、恢复和会话", async (t) => {
  const { client, password } = await server(t),
    a = client(),
    b = client();
  await assert.rejects(a.api("me"), /登录/);
  await a.login();
  await a.api("createUser", { name: "家人", password });
  await b.login("家人");
  await assert.rejects(b.api("createUser", { name: "no", password }), /管理员/);
  const id = await a.upload("家中记录.html", "abc");
  const get = () => b.raw("/file/" + id);
  assert.equal((await get()).ok, false);
  await assert.rejects(b.api("trash", { id }));
  await a.api("share", { id });
  assert.equal((await b.api("list", { mode: "family" })).items[0].mine, false);
  assert.match((await get()).headers.get("content-disposition"), /attachment/);
  assert.equal(await (await get()).text(), "abc");
  await a.api("share", { id });
  assert.equal((await get()).ok, false);
  await a.api("trash", { id });
  assert.equal((await a.api("list", { mode: "trash" })).total, 1);
  await a.api("restore", { id });
  await a.api("trash", { id });
  await a.api("purge", { id });
  assert.equal((await a.api("list", { mode: "trash" })).total, 0);
  const c = client();
  await c.login();
  await a.api("password", { old: password, password: password + "new" });
  await assert.rejects(c.api("me"), /登录/);
  await assert.rejects(c.login());
  await a.api("logout");
  await assert.rejects(a.api("me"));
});
test("目录、重名、搜索、收藏和移动", async (t) => {
  const { client } = await server(t),
    a = client();
  await a.login();
  const dir = (await a.api("mkdir", { name: "相片" })).id;
  const sub = (await a.api("mkdir", { name: "一月", parent: dir })).id;
  await assert.rejects(a.api("move", { id: dir, parent: sub }));
  await assert.rejects(a.api("trash", { id: dir }));
  const id = await a.upload("a.JPG", "", { parent: sub });
  await a.upload("a.JPG", "", { parent: sub });
  assert.equal((await a.api("list", { parent: sub })).path.length, 2);
  assert.equal(
    (await a.api("list", { mode: "image", search: "(1)" })).total,
    1,
  );
  await a.api("rename", { id, name: "春天.png" });
  await a.api("star", { id });
  await a.api("move", { id, parent: "" });
  assert.equal(
    (await a.api("list", { mode: "star" })).items[0].name,
    "春天.png",
  );
  assert.equal(
    (await a.api("list", { mode: "search", search: "春" })).total,
    1,
  );
  await assert.rejects(a.api("rename", { id, name: "../a" }));
});
test("大文件、重启续传、范围读取、备份校验及去重", async (t) => {
  const { client, restart } = await server(t),
    a = client();
  await a.login();
  const body = Buffer.alloc(4194307, 44);
  body.write("end", 4194304);
  const sha256 = createHash("sha256").update(body).digest("hex");
  const v = {
    name: "旅行.mp4",
    size: body.length,
    sha256,
    folders: ["手机备份", "安卓", "相机"],
  };
  const { id } = await a.api("begin", v);
  assert.equal((await a.chunk(id, 0, body)).status, 413);
  assert.ok((await a.chunk(id, 0, body.subarray(0, 4194304))).ok);
  assert.ok(!(await a.chunk(id, 0, "abc")).ok);
  await assert.rejects(a.api("finish", { id }));
  assert.equal((await a.api("list", { mode: "video" })).total, 0);
  await restart();
  assert.equal((await a.api("begin", v)).offset, 4194304);
  assert.ok((await a.chunk(id, 4194304, "end")).ok);
  assert.equal((await a.api("finish", { id })).sha256, sha256);
  assert.ok((await a.api("begin", v)).done);
  const range = await a.raw("/file/" + id, { headers: { range: "bytes=-3" } });
  assert.equal(range.status, 206);
  assert.equal(await range.text(), "end");
  assert.equal(
    (await a.raw("/file/" + id, { headers: { range: "bytes=9000000-" } }))
      .status,
    416,
  );
  assert.deepEqual(
    Buffer.from(await (await a.raw("/file/" + id)).arrayBuffer()),
    body,
  );
  await assert.rejects(a.upload("bad", "abc", { sha256 }), /校验失败/);
  assert.equal((await a.api("pending")).length, 0);
});

test("并发上传、任务清理、设备移除和恢复重名", async (t) => {
  const { client } = await server(t);
  const a = client(),
    b = client();
  await a.login();
  await b.login();
  const session = (await a.api("sessions")).find((item) => !item.current);
  await a.api("revoke", { session: session.id });
  await assert.rejects(b.api("me"), /登录/);
  const first = await a.upload("故事.txt", "abc");
  await a.api("trash", { id: first });
  await Promise.all(
    Array.from({ length: 6 }, () => a.upload("故事.txt", "hello")),
  );
  await a.api("restore", { id: first });
  const items = (await a.api("list")).items;
  assert.equal(items.length, 7);
  assert.equal(new Set(items.map((x) => x.name)).size, 7);
  const { id } = await a.api("begin", { name: "temp", size: 100 });
  await a.chunk(id, 0, "abc");
  assert.equal((await a.api("status", { id })).offset, 3);
  await a.api("cancel", { id });
  assert.equal((await a.api("pending")).length, 0);
});
test("停机校验可发现损坏的原件", async (t) => {
  const { spawnSync } = await import("node:child_process");
  const { writeFile } = await import("node:fs/promises");
  const { join } = await import("node:path");
  const { client, data, stop } = await server(t);
  const a = client();
  await a.login();
  const id = await a.upload("verify.bin", "12345");
  const check = () =>
    spawnSync(process.env.SERVER || "target/release/qiyun", ["--verify"], {
      env: { ...process.env, QIYUN_DATA: data },
      encoding: "utf8",
      timeout: 5000,
    });
  assert.notEqual(check().status, 0);
  await stop();
  assert.equal(check().status, 0);
  await writeFile(join(data, "admin", "verify.bin"), "54321");
  const bad = check();
  assert.notEqual(bad.status, 0);
  assert.ok(bad.stderr.includes(id));
});
