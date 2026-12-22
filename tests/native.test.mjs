import { test } from "node:test";
import assert from "node:assert/strict";
import { join } from "node:path";
import {
  mkdir,
  writeFile,
  readFile,
  readdir,
  rename,
  symlink,
  unlink,
  cp,
  rm,
} from "node:fs/promises";
import { spawnSync } from "node:child_process";
import { createHash, randomUUID } from "node:crypto";
import { server } from "./helpers.mjs";

const hash = (data) => createHash("sha256").update(data).digest("hex");
const cli = (data, ...args) =>
  spawnSync(process.env.SERVER || "target/release/qiyun", args, {
    env: {
      ...process.env,
      QIYUN_DATA: data,
      QIYUN_POOLS: "{}",
      QIYUN_PASSWORD: randomUUID(),
      QIYUN_ADMIN: "admin",
    },
    timeout: 10000,
    encoding: "utf8",
  });
const ok = (r) => assert.equal(r.status, 0, r.stderr);
const get = (path) => readFile(path, "utf8");

test("原名与空目录、上传分块、批量回收、密封包、磁盘冲突", async (t) => {
  const { data, client } = await server(t),
    a = client(),
    root = join(data, "admin");
  await a.login();
  const folders = ["手机备份", "小米", "DCIM", "Camera"],
    name = "风景 001.jpg";
  const v = { name, size: 5, folders, sha256: hash("photo") };
  const { id } = await a.api("begin", v);
  await a.chunk(id, 0, "photo");
  const native = join(root, ...folders, name);
  assert.equal(await get(join(data, ".qiyun", "uploads", id)), "photo");
  await assert.rejects(get(native));
  await assert.rejects(a.api("rescan"), /上传/);
  await writeFile(native, "other");
  await assert.rejects(a.api("finish", { id }));
  assert.equal(await get(native), "other");
  await unlink(native);
  await a.api("finish", { id });
  assert.equal(await get(native), "photo");
  const parent = (await a.api("list")).items[0].id;
  await a.api("rename", { id: parent, name: "旧手机" });
  const moved = join(root, "旧手机", ...folders.slice(1), name);
  assert.equal(await get(moved), "photo");
  const sealed = await a.upload("密码.qyv", "cipher", { sealed: true });
  assert.deepEqual(await readdir(root), ["旧手机"]);
  await a.api("discard", { ids: [id, sealed] });
  for (const k of [id, sealed]) {
    assert.ok(await get(join(data, ".qiyun", "trash", k)));
    await a.api("restore", { id: k });
  }
  assert.equal(await get(join(data, ".qiyun", "sealed", sealed)), "cipher");
  assert.equal(await get(moved), "photo");
  assert.equal((await a.api("rescan")).files, 1);
  for (const bad of [".qiyun", "..", "CON.txt", "a:b", "abc."])
    await assert.rejects(a.api("mkdir", { name: bad }));
});
test("磁盘扫描识别外部文件、改名、同长度改写和缺失恢复，限制管理员", async (t) => {
  const { data, client, password, restart, stop } = await server(t),
    a = client(),
    b = client(),
    root = join(data, "admin"),
    dir = join(root, "相册");
  await a.login();
  await a.api("createUser", { name: "家人", password });
  await b.login("家人");
  await assert.rejects(b.api("rescan"), /管理员/);
  await mkdir(join(dir, "空目录"), { recursive: true });
  await cp("web/cover.jpg", join(dir, "画.jpg"));
  await writeFile(join(root, "notes.txt"), "noted");
  await mkdir(join(data, "未注册"));
  await writeFile(join(data, "未注册", "略过.txt"), "private");
  const first = await a.api("rescan");
  assert.equal(first.added, 4);
  assert.equal(first.files, 2);
  assert.equal((await b.api("list")).total, 0);
  const photo = (await a.api("list", { mode: "timeline" })).items[0];
  assert.equal(photo.meta.width, 850);
  const { id } = (await a.api("list", { mode: "doc" })).items[0];
  await a.api("star", { id });
  await a.api("share", { id });
  await rename(join(root, "notes.txt"), join(dir, "资料.txt"));
  assert.equal((await a.api("rescan")).moved, 1);
  assert.equal((await a.api("list", { mode: "star" })).items[0].id, id);
  const path = join(dir, "资料.txt");
  const backup = {
    name: "资料.txt",
    size: 5,
    folders: ["相册"],
    sha256: hash("noted"),
  };
  assert.equal((await a.api("begin", backup)).id, id);
  await writeFile(path, "other");
  assert.equal((await a.api("rescan")).updated, 1);
  assert.equal((await b.raw("/file/" + id)).ok, false);
  assert.equal(
    (await a.api("list", { mode: "doc" })).items[0].hash,
    hash("other"),
  );
  await unlink(path);
  assert.equal((await a.api("rescan")).missing, 1);
  assert.equal((await a.api("list", { mode: "star" })).total, 0);
  await restart();
  await writeFile(path, "other");
  assert.equal((await a.api("rescan")).restored, 1);
  assert.equal((await a.api("list", { mode: "star" })).items[0].id, id);
  assert.equal((await a.api("rescan")).unchanged, 4);
  await stop();
  ok(cli(data, "--rescan"));
  ok(cli(data, "--verify"));
});
test("链接越界或挂载缺失时扫描回滚", async (t) => {
  const { data, client } = await server(t),
    a = client(),
    base = join(data, "admin");
  await a.login();
  await writeFile(join(base, "extra.txt"), "not indexed");
  await symlink(
    join(data, ".qiyun"),
    join(base, "link"),
    process.platform === "win32" ? "junction" : "dir",
  );
  await assert.rejects(a.api("rescan"));
  assert.equal((await a.api("list")).total, 0);
  await rename(base, join(data, "gone"));
  await assert.rejects(a.api("rescan"));
});
test("索引丢失不静默建库，指定重建可恢复文件与目录", async (t) => {
  const { data, client, stop } = await server(t),
    a = client();
  await a.login();
  await a.upload("原件.jpg", "file");
  await a.api("mkdir", { name: "空目录" });
  await stop();
  assert.notEqual(cli(data, "--rebuild").status, 0);
  await rename(join(data, ".qiyun"), join(data, "previous"));
  assert.notEqual(cli(data, "--verify").status, 0);
  assert.notEqual(cli(data).status, 0);
  const r = cli(data, "--rebuild");
  ok(r);
  assert.match(r.stdout, /"added":2/);
  ok(cli(data, "--verify"));
  assert.equal(await get(join(data, "admin", "原件.jpg")), "file");
});
test("未提交磁盘移动的断电恢复", async (t) => {
  const { data, client, stop, restart } = await server(t),
    a = client();
  await a.login();
  await a.upload("a.txt", "abc");
  await stop();
  await rename(join(data, "admin", "a.txt"), join(data, "admin", "b.txt"));
  await writeFile(
    join(data, ".qiyun", "journal", hash("op")),
    JSON.stringify([{ pool: "local", from: "admin/a.txt", to: "admin/b.txt" }]),
  );
  await restart();
  assert.equal(await get(join(data, "admin", "a.txt")), "abc");
  assert.deepEqual(await readdir(join(data, ".qiyun", "journal")), []);
});
test(
  "旧版迁移保护、损坏检测、可续传和回收站",
  { skip: !process.env.PREVIOUS_SERVER },
  async (t) => {
    const current = process.env.SERVER || "target/release/qiyun";
    process.env.SERVER = process.env.PREVIOUS_SERVER;
    const { data, client, stop } = await server(t);
    process.env.SERVER = current;
    const a = client();
    await a.login();
    const id = await a.upload("原名.txt", "data");
    const trash = await a.upload("trash.txt", "removed");
    await a.api("trash", { id: trash });
    const pending = (await a.api("begin", { name: "上传中", size: 9 })).id;
    await a.chunk(pending, 0, "part");
    const dest = data + "-copy",
      bad = data + "-bad";
    t.after(async () => {
      for (const dir of [dest, bad])
        await rm(dir, { recursive: true, force: true });
    });
    assert.notEqual(cli(data, "--migrate-to", dest).status, 0);
    await stop();
    assert.notEqual(cli(data, "--verify").status, 0);
    ok(cli(data, "--migrate-to", dest));
    assert.notEqual(cli(data, "--migrate-to", dest).status, 0);
    assert.equal(await get(join(dest, "admin", "原名.txt")), "data");
    assert.equal(await get(join(dest, ".qiyun", "uploads", pending)), "part");
    assert.equal(await get(join(dest, ".qiyun", "trash", trash)), "removed");
    const old = join(data, "objects", id);
    assert.equal(await get(old), "data");
    await writeFile(old, "xxxx");
    assert.notEqual(cli(data, "--migrate-to", bad).status, 0);
    assert.notEqual(cli(bad, "--verify").status, 0);
    assert.equal(await get(old), "xxxx");
  },
);
