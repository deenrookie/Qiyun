import { test } from "node:test";
import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { createHash } from "node:crypto";
import { readFile, writeFile, utimes, readdir } from "node:fs/promises";
import { join } from "node:path";
import { setTimeout as wait } from "node:timers/promises";
import { spawnSync } from "node:child_process";
import { server } from "./helpers.mjs";

const sha = (b) => createHash("sha256").update(b).digest("hex");
const router = { QIYUN_PROFILE: "router" };
test("storage: failed SQL commit after rename restores the verified upload for retry", async (t) => {
  const { s, c, meta } = await setup(t);
  const bytes = Buffer.from("preserve this complete but unacknowledged file");
  const { id } = await c.api("begin", {
    name: "retry.mov",
    size: bytes.length,
    sha256: sha(bytes),
  });
  assert.ok((await c.chunk(id, 0, bytes)).ok);
  // A deferred constraint fires on COMMIT, after the file moves and syncs.
  const db = new DatabaseSync(join(meta, "index.db"));
  try {
    db.exec(`CREATE TABLE failed_commit(file TEXT REFERENCES files(id) DEFERRABLE INITIALLY DEFERRED);
      CREATE TRIGGER force_rollback AFTER INSERT ON fs_commits BEGIN
        INSERT INTO failed_commit VALUES('missing');
      END;`);
    await assert.rejects(c.api("finish", { id }));
    assert.deepEqual(await readFile(join(meta, "uploads", id)), bytes);
    assert.deepEqual(await readdir(join(meta, "journal")), []);
    assert.equal((await c.api("list", { mode: "timeline" })).total, 0);
    assert.equal(
      db.prepare("SELECT count(*) n FROM events WHERE action='finish'").get().n,
      0,
    );
    db.exec("DROP TRIGGER force_rollback; DROP TABLE failed_commit");
  } finally {
    db.close();
  }
  await s.restart();
  assert.equal((await c.api("status", { id })).offset, bytes.length);
  assert.equal((await c.api("finish", { id })).sha256, sha(bytes));
  assert.deepEqual(
    Buffer.from(await (await c.raw("/file/" + id)).arrayBuffer()),
    bytes,
  );
  await checkDisk(s);
});
async function setup(t, opts = router) {
  const s = await server(t, opts);
  const c = s.client();
  await c.login();
  return { s, c, meta: join(s.data, ".qiyun") };
}
async function checkDisk(s) {
  await s.stop();
  const result = spawnSync(
    process.env.SERVER || "target/release/qiyun",
    ["--verify"],
    {
      env: { ...process.env, ...router, QIYUN_DATA: s.data, QIYUN_POOLS: "{}" },
      timeout: 60000,
    },
  );
  assert.equal(result.status, 0, result.stderr.toString());
}
test("storage: SQL writer does not stall browsing, status or an unrelated chunk", async (t) => {
  const { c, s, meta } = await setup(t);
  const { id } = await c.api("begin", { name: "data.mov", size: 2 });
  const db = new DatabaseSync(join(meta, "index.db"));
  db.exec("UPDATE seen SET last=0; BEGIN IMMEDIATE");
  let timedOut = false;
  const timer = setTimeout(() => {
    timedOut = true;
    db.exec("ROLLBACK");
  }, 3000);
  try {
    const [page, status, first] = await Promise.all([
      c.api("list", { mode: "timeline" }),
      c.api("status", { id }),
      c.chunk(id, 0, Buffer.from("a")),
    ]);
    assert.equal(page.total, 0);
    assert.equal(status.done, false);
    assert.equal(first.status, 200);
    assert.equal(timedOut, false);
  } finally {
    clearTimeout(timer);
    if (!timedOut) db.exec("ROLLBACK");
    db.close();
  }
  await s.restart();
  assert.equal((await c.api("status", { id })).offset, 1);
  assert.ok((await c.chunk(id, 1, Buffer.from("b"))).ok);
  assert.equal((await c.api("finish", { id })).sha256, sha("ab"));
  await checkDisk(s);
});

test("storage: incremental upload, interrupted finish, lost acknowledgement and durable EXIF", async (t) => {
  const { s, c, meta } = await setup(t);
  const jpg = await readFile("web/cover.jpg");
  const data = Buffer.concat([jpg, Buffer.alloc(5 * 1024 * 1024, 29)]);
  const hash = sha(data);
  const { id } = await c.api("begin", {
    name: "durable.jpg",
    size: data.length,
    sha256: hash,
  });
  const split = 4 * 1024 * 1024;
  assert.ok((await c.chunk(id, 0, data.subarray(0, split))).ok);
  await assert.rejects(c.api("finish", { id }));
  assert.equal((await c.chunk(id, 0, data.subarray(0, 3))).status, 400);
  assert.ok((await c.chunk(id, split, data.subarray(split))).ok);
  assert.equal((await c.api("finish", { id })).sha256, hash);
  await s.restart();
  assert.equal((await c.api("finish", { id })).sha256, hash);
  assert.deepEqual(
    Buffer.from(await (await c.raw("/file/" + id)).arrayBuffer()),
    data,
  );
  for (let n = 0; n < 70; n++) {
    const page = await c.api("list", { mode: "timeline" });
    assert.equal(page.total, 1);
    if (page.items[0].meta?.width === 850) break;
    assert.ok(n < 69, "index did not recover");
    await wait(100);
  }
  const db = new DatabaseSync(join(meta, "index.db"));
  assert.equal(db.prepare("SELECT count(*) n FROM batch_index").get().n, 0);
  assert.equal(
    db.prepare("SELECT count(*) n FROM events WHERE action='finish'").get().n,
    1,
  );
  db.close();
  await checkDisk(s);
});

test("storage: private stage edits, incorrect digest, resumed prefixes and no checksum", async (t) => {
  const { s, c, meta } = await setup(t);
  for (const when of ["middle", "end", "restart", "sender"]) {
    const { id } = await c.api("begin", {
      name: when + ".mov",
      size: 6,
      sha256: sha("abcdef"),
    });
    const file = join(meta, "uploads", id);
    assert.ok((await c.chunk(id, 0, Buffer.from("abc"))).ok);
    if (when === "restart") await s.restart();
    if (when === "middle" || when === "restart") {
      await writeFile(file, "xyz");
      await utimes(file, 100, 100);
    }
    assert.ok(
      (await c.chunk(id, 3, Buffer.from(when === "sender" ? "bad" : "def"))).ok,
    );
    if (when === "end") {
      await writeFile(file, "defabc");
      await utimes(file, 100, 100);
    }
    await assert.rejects(c.api("finish", { id }), /校验/);
    assert.equal((await c.api("list", { mode: "timeline" })).total, 0);
  }
  assert.deepEqual(await c.api("pending"), []);
  assert.deepEqual(await readdir(join(meta, "uploads")), []);
  const { id } = await c.api("begin", { name: "legacy.mov", size: 3 });
  assert.ok((await c.chunk(id, 0, Buffer.from("raw"))).ok);
  assert.equal((await c.api("finish", { id })).sha256, sha("raw"));
  await checkDisk(s);
});

test("storage: concurrent append, finish and cancellation never publish partial files", async (t) => {
  const { s, c, meta } = await setup(t, { QIYUN_PROFILE: "full" });
  const data = Buffer.alloc(1024 * 1024, 71);
  for (let n = 0; n < 10; n++) {
    const { id } = await c.api("begin", {
      name: n + ".mov",
      size: data.length,
      sha256: sha(data),
    });
    const acks = await Promise.all([
      c.chunk(id, 0, data),
      c.chunk(id, 0, data),
    ]);
    assert.deepEqual(acks.map((r) => r.status).sort(), [200, 400]);
    const res = await Promise.allSettled([
      c.api("finish", { id }),
      c.api("cancel", { id }),
    ]);
    assert.equal(res.filter((r) => r.status === "fulfilled").length, 1);
    if (res[0].status === "fulfilled") {
      assert.equal(res[0].value.sha256, sha(data));
      assert.deepEqual(
        Buffer.from(await (await c.raw("/file/" + id)).arrayBuffer()),
        data,
      );
    } else assert.ok(!(await c.raw("/file/" + id)).ok);
  }
  assert.deepEqual(await readdir(join(meta, "uploads")), []);
  assert.deepEqual(await c.api("pending"), []);
  await checkDisk(s);
});
