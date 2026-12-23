import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { join } from "node:path";
import { readFile, readdir, writeFile, rm, mkdtemp } from "node:fs/promises";
import { tmpdir } from "node:os";
import { DatabaseSync } from "node:sqlite";
import { spawnSync } from "node:child_process";
import { setTimeout as wait } from "node:timers/promises";
import { server } from "./helpers.mjs";

const sha = (b) => createHash("sha256").update(b).digest("hex");
const MiB = 1 << 20;
const row = (name, data, extra = {}) => ({
  data: Buffer.from(data),
  meta: {
    name,
    size: Buffer.byteLength(data),
    sha256: sha(data),
    folders: ["手机", "相册"],
    modified: 1710806400,
    ...extra,
  },
});
const frame = (rows) => {
  const meta = Buffer.from(JSON.stringify(rows.map((r) => r.meta)));
  const len = Buffer.alloc(4);
  len.writeUInt32BE(meta.length);
  return Buffer.concat([len, meta, ...rows.map((r) => r.data)]);
};
const send = (client, body) => client.raw("/batch", { method: "PUT", body });
async function batch(client, rows) {
  const response = await send(client, frame(rows));
  const json = await response.json();
  assert.equal(response.status, 200, JSON.stringify(json).slice(0, 240));
  assert.deepEqual(
    json.items.map((f) => f.sha256),
    rows.map((r) => sha(r.data)),
  );
  return json.items;
}
const dbPath = (s) => join(s.data, ".qiyun", "index.db");
async function setup(t, options = {}) {
  const s = await server(t, { QIYUN_PROFILE: "router", ...options });
  const c = s.client();
  await c.login();
  assert.equal((await c.api("me")).batchV1, true);
  return { s, c };
}
async function eventually(check) {
  for (let i = 0; i < 120; i++) {
    if (await check()) return;
    await wait(100);
  }
  assert.fail("timed out waiting for background task");
}

test("Live Photos: linked originals, replay, collision, isolation and trash", async (t) => {
  const { s, c } = await setup(t);
  assert.equal((await c.api("me")).batchLiveV1, true);
  const still = row("A.HEIC", "image");
  const movie = row("B.MOV", "motion", { paired: true });
  const [a, b] = await batch(c, [still, movie]);
  const [x, y] = await batch(c, [
    row("A.HEIC", "new"),
    row("A.MOV", "new movie", { paired: true }),
  ]);
  const list = async () => (await c.api("list", { mode: "timeline" })).items;
  const pair = async (id) => (await list()).find((f) => f.id === id).motionId;
  assert.equal(await pair(a.id), b.id);
  assert.equal(await pair(x.id), y.id);
  assert.equal((await list()).find((f) => f.id === x.id).name, "A (1).HEIC");
  await s.restart();
  assert.deepEqual(
    (await batch(c, [still, movie])).map((f) => f.id),
    [a.id, b.id],
  );
  assert.equal((await list()).length, 4);
  await c.api("discard", { ids: [b.id] });
  assert.equal(await pair(a.id), null);
  await c.api("restore", { id: b.id });
  assert.equal(await pair(a.id), b.id);
  await c.api("createUser", { name: "second", password: s.password });
  const other = s.client();
  await other.login("second");
  const second = await batch(other, [still, movie]);
  assert.notEqual(second[0].id, a.id);
  assert.equal(
    (await other.api("list", { mode: "timeline" })).items.find(
      (f) => f.id === second[0].id,
    ).motionId,
    second[1].id,
  );
  const alt = row("another.mov", "other", { paired: true });
  assert.equal((await send(c, frame([still, alt]))).status, 400);
  assert.equal(await pair(a.id), b.id);
  assert.equal((await list()).length, 4);
  for (const [id, body] of [
    [a.id, still.data],
    [b.id, movie.data],
  ]) {
    assert.deepEqual(
      Buffer.from(await (await c.raw("/file/" + id)).arrayBuffer()),
      body,
    );
  }
});
test("Live Photos: reject invalid pairs, resume only the conflicting component, preserve queue", async (t) => {
  const { s, c } = await setup(t);
  const a = row("P.jpg", "image"),
    b = row("P.mov", "abcdef", { paired: true });
  for (const items of [
    [b],
    [a, row("P.mov", "abc")],
    [row("abc.txt", "abc"), b],
    [a, row("v.mp4", "a", { paired: true })],
    [a, row("v.mov", "b", { paired: true, folders: ["Other"] })],
    [a, b, b],
    [a, row("x.mov", "x", { paired: true, size: 4 * MiB + 1 })],
    [a, row("x.mov", "", { paired: true })],
    [a, row("x.mov", "abc", { paired: true, sha256: sha("bad") })],
  ]) {
    assert.equal((await send(c, frame(items))).status, 400);
  }
  const { id } = await c.api("begin", b.meta);
  assert.ok((await c.chunk(id, 0, Buffer.from("abc"))).ok);
  const res = await send(c, frame([a, b]));
  assert.equal(res.status, 409);
  const info = await res.json();
  assert.ok(info.resume && info.index === 1);
  assert.equal((await c.api("list", { mode: "timeline" })).total, 0);
  assert.equal((await c.api("status", { id })).offset, 3);
  assert.ok((await c.chunk(id, 3, Buffer.from("def"))).ok);
  await c.api("finish", { id });
  const ids = await batch(c, [a, b]);
  assert.equal(ids[1].id, id);
  assert.equal(
    (await c.api("list", { mode: "timeline" })).items.find(
      (f) => f.id === ids[0].id,
    ).motionId,
    id,
  );
  assert.deepEqual(await c.api("pending"), []);
  assert.deepEqual(await readdir(join(s.data, ".qiyun", "batches")), []);
});

test("batch: exact originals, Unicode, duplicates, distinct same-name files, web retry, albums", async (t) => {
  const { s, c } = await setup(t);
  const img = await readFile("web/cover.jpg");
  const a = row("山.jpg", img),
    b = row("山.jpg", "two"),
    empty = row("空.txt", "");
  const rows = [a, b, a, empty];
  const receipts = await batch(c, rows);
  assert.deepEqual(
    receipts.map((x) => x.existing),
    [false, false, true, false],
  );
  assert.equal(receipts[2].id, receipts[0].id);
  assert.deepEqual(
    (await batch(c, rows)).map((f) => f.id),
    receipts.map((f) => f.id),
  );
  const dest = join(s.data, "admin", "手机", "相册");
  assert.deepEqual(await readFile(join(dest, "山.jpg")), img);
  assert.equal(await readFile(join(dest, "山 (1).jpg"), "utf8"), "two");
  assert.deepEqual(await readdir(join(s.data, ".qiyun", "batches")), []);
  await eventually(async () =>
    (await c.api("list", { mode: "timeline" })).items.some(
      (i) => i.meta.width > 0,
    ),
  );
  const parent = (await c.api("mkdir", { name: "Web" })).id;
  const web = row("sample.jpg", img, {
    key: sha(randomUUID()),
    parent,
    folders: undefined,
    sha256: "",
  });
  const webIds = await batch(c, [web]);
  assert.equal((await batch(c, [web]))[0].id, webIds[0].id);
  web.meta.key = sha(randomUUID());
  assert.notEqual((await batch(c, [web]))[0].id, webIds[0].id);
  assert.equal((await c.api("list", { mode: "all", parent })).total, 2);
  const album = await c.api("newAlbum", { name: "Favorites" });
  await c.api("collect", { id: album.id, ids: webIds.map((r) => r.id) });
  assert.equal(
    (await c.api("list", { mode: "album", parent: album.id })).total,
    1,
  );
  await s.stop();
  const db = new DatabaseSync(dbPath(s));
  db.prepare("INSERT OR IGNORE INTO batch_index VALUES(?)").run(webIds[0].id);
  db.prepare("UPDATE details SET meta='' WHERE file=?").run(webIds[0].id);
  db.close();
  await s.restart();
  await eventually(
    async () =>
      (await c.api("list", { mode: "album", parent: album.id })).items[0].meta
        .width > 0,
  );
});

test("batch: rejects malformed, oversized, partial, mixed-hash, sealed and unsafe paths atomically", async (t) => {
  const { s, c } = await setup(t);
  const good = row("a.jpg", "a");
  const invalid = [
    [],
    Array(33).fill(good),
    [good, row("bad.txt", "b", { sha256: sha("x") })],
    [good, row("../x", "b")],
    [row("x", "b", { folders: [".."] })],
    [row("x", "b", { folders: [".qiyun"] })],
    [row("x", "b", { sealed: true })],
    [row("x.mp4", "x")],
    [row("x", "b", { size: 4 * MiB + 1 })],
    Array(5).fill(row("x", "a", { size: 4 * MiB })),
    [row("x", "a", { sha256: "" })],
    [row("x", "a", { parent: sha("p") })],
    [row("x", "a", { key: "a", folders: undefined })],
  ];
  for (const bad of invalid)
    assert.equal((await send(c, frame(bad))).status, 400);
  for (const wire of [
    Buffer.from([0, 1, 0, 1]),
    Buffer.alloc(1),
    frame([good]).subarray(0, -1),
    Buffer.concat([frame([good]), Buffer.from("x")]),
  ])
    assert.equal((await send(c, wire)).status, 400);
  assert.equal((await send(s.client(), frame([good]))).status, 401);
  assert.equal(
    (await fetch(s.url + "/batch", { method: "PUT", body: frame([good]) }))
      .status,
    403,
  );
  assert.equal((await c.api("list", { mode: "search" })).total, 0);
  assert.deepEqual(await c.api("pending"), []);
  assert.deepEqual(await readdir(join(s.data, ".qiyun", "batches")), []);
});

test("batch: interrupted request, revoked session, user isolation, legacy partial stays resumable", async (t) => {
  const { s, c } = await setup(t);
  const file = row("file.txt", "ABCDEF");
  const { id } = await c.api("begin", file.meta);
  assert.ok((await c.chunk(id, 0, Buffer.from("AB"))).ok);
  assert.equal(
    (await send(c, frame([row("first.txt", "x"), file]))).status,
    409,
  );
  assert.equal((await c.api("status", { id })).offset, 2);
  assert.equal(
    (await c.api("list", { mode: "search", search: "first.txt" })).total,
    0,
  );
  assert.ok((await c.chunk(id, 2, Buffer.from("CDEF"))).ok);
  await c.api("finish", { id });
  assert.equal((await batch(c, [file]))[0].id, id);
  await c.api("createUser", { name: "test", password: s.password });
  const other = s.client();
  await other.login("test");
  assert.equal((await other.api("backupIndex")).items.length, 0);
  const parent = (await c.api("mkdir", { name: "private" })).id;
  assert.equal(
    (
      await send(
        other,
        frame([
          row("x", "abc", { parent, folders: undefined, key: sha("key") }),
        ]),
      )
    ).status,
    400,
  );
  assert.notEqual((await batch(other, [file]))[0].id, id);
  const slow = frame([row("slow.txt", Buffer.alloc(500000))]);
  const staged = join(s.data, ".qiyun", "batches");
  for (const revoke of [false, true]) {
    const controller = new AbortController();
    const stream = new TransformStream();
    const writer = stream.writable.getWriter();
    const response = other
      .raw("/batch", {
        method: "PUT",
        body: stream.readable,
        duplex: "half",
        signal: controller.signal,
      })
      .catch((e) => e);
    await writer.write(slow.subarray(0, -1));
    await eventually(async () => (await readdir(staged)).length === 1);
    // A stalled client cannot hold a database write lock.
    await c.api("mkdir", { name: "free-" + revoke });
    if (revoke) {
      await other.api("logout");
      await writer.write(slow.subarray(-1));
      await writer.close();
      assert.equal((await response).status, 401);
    } else {
      controller.abort();
      await writer.abort().catch(() => {});
      await response;
    }
    await eventually(async () => (await readdir(staged)).length === 0);
  }
  assert.deepEqual(await readdir(join(s.data, "test", "手机", "相册")), [
    "file.txt",
  ]);
});

test("batch: multiple storage pools, conflict, simultaneous identical submissions, journal replay", async (t) => {
  const pool = await mkdtemp(join(tmpdir(), "qy-batch-"));
  t.after(() => rm(pool, { recursive: true, force: true, maxRetries: 3 }));
  const { s, c } = await setup(t, {
    QIYUN_POOLS: JSON.stringify({ disk: pool }),
  });
  await c.api("poolDefault", { id: "disk" });
  const a = row("a.txt", "ok"),
    b = row("b.txt", "ok2");
  const [left, right] = await Promise.all([batch(c, [a, b]), batch(c, [a, b])]);
  assert.deepEqual(
    left.map((r) => r.id),
    right.map((r) => r.id),
  );
  const dir = join(pool, "qiyun-files", "admin", "手机", "相册");
  await writeFile(join(dir, "outside.txt"), "external");
  assert.equal(
    (await send(c, frame([row("absent.txt", "z"), row("outside.txt", "new")])))
      .status,
    400,
  );
  assert.equal(await readFile(join(dir, "outside.txt"), "utf8"), "external");
  assert.ok(!(await readdir(dir)).includes("absent.txt"));
  await s.stop();
  // Simulate a crash after the first rename, before SQLite commit.
  const journal = join(s.data, ".qiyun", "journal"),
    stage = join(pool, "qiyun-files", ".qiyun", "batches");
  const steps = ["one", "two"].map((n) => ({
    pool: "disk",
    from: ".qiyun/batches/" + sha(n),
    to: "admin/手机/相册/" + n,
  }));
  await writeFile(join(dir, "one"), "temporary");
  await writeFile(join(stage, sha("two")), "temporary");
  steps.push({
    pool: "disk",
    from: ".qiyun/batches/" + sha("three"),
    to: "admin/missing/three",
  });
  await writeFile(join(stage, sha("three")), "not moved");
  await writeFile(join(dir, "two"), "independent external file");
  await writeFile(join(journal, sha("rollback")), JSON.stringify(steps));
  const committed = sha("committed");
  const db = new DatabaseSync(dbPath(s));
  db.prepare("INSERT INTO fs_commits VALUES(?)").run(committed);
  db.close();
  await writeFile(
    join(journal, committed),
    JSON.stringify([{ ...steps[0], to: "admin/手机/相册/a.txt" }]),
  );
  await s.restart();
  assert.deepEqual(await readdir(stage), []);
  assert.deepEqual(await readdir(journal), []);
  assert.ok(!(await readdir(dir)).includes("one"));
  assert.equal(
    await readFile(join(dir, "two"), "utf8"),
    "independent external file",
  );
  assert.equal(await readFile(join(dir, "a.txt"), "utf8"), "ok");
});

test("batch: 16 MiB boundary and old client compatibility", async (t) => {
  const { c } = await setup(t, { QIYUN_PROFILE: "full" });
  const rows = Array.from({ length: 4 }, (_, i) =>
    row("large" + i + ".txt", Buffer.alloc(4 * MiB, i)),
  );
  const result = await batch(c, rows);
  for (let i = 0; i < 4; i++) {
    const data = await (await c.raw("/file/" + result[i].id)).arrayBuffer();
    assert.equal(sha(Buffer.from(data)), rows[i].meta.sha256);
  }
  const old = await c.upload("legacy.txt", Buffer.from("works"));
  assert.equal(await (await c.raw("/file/" + old)).text(), "works");
});

test("batch: many originals, compact cursor index, replay and offline verification", async (t) => {
  const { s, c } = await setup(t);
  const count = Number(process.env.QY_BATCH_COUNT || 545);
  const image = await readFile("web/cover.jpg");
  const expected = new Set();
  const start = Date.now();
  for (let i = 0; i < count; i += 32) {
    const rows = Array.from({ length: Math.min(count - i, 32) }, (_, j) => {
      const entry = row(
        "pic-" + (i + j) + ".jpg",
        Buffer.concat([image, Buffer.from(String(i + j))]),
      );
      expected.add(entry.meta.sha256);
      return entry;
    });
    await batch(c, rows);
    if (i === 0) assert.ok((await batch(c, rows)).every((x) => x.existing));
  }
  console.log("batch: %d originals in %d ms", count, Date.now() - start);
  let cursor = 0;
  while (true) {
    const page = await c.api("backupIndex", { cursor });
    assert.ok(
      page.items.length > 0 && page.items.length <= 512 && page.cursor > cursor,
    );
    for (const f of page.items) assert.ok(expected.delete(f.hash));
    if (!page.more) break;
    cursor = page.cursor;
  }
  assert.equal(expected.size, 0);
  assert.equal((await c.api("list", { mode: "timeline" })).total, count);
  assert.equal(
    (await readdir(join(s.data, "admin", "手机", "相册"))).length,
    count,
  );
  await s.stop();
  const verify = spawnSync(
    process.env.SERVER || "target/release/qiyun",
    ["--verify"],
    {
      env: {
        ...process.env,
        QIYUN_DATA: s.data,
        QIYUN_POOLS: "{}",
        QIYUN_PROFILE: "router",
      },
      timeout: 240000,
    },
  );
  assert.equal(verify.status, 0, verify.stderr?.toString());
});

if (process.env.QY_BATCH_COMPARE === "1") {
  test("batch: paired small file timing with identical router profiles", async (t) => {
    const image = await readFile("web/cover.jpg");
    const count = 256;
    const rows = Array.from({ length: count }, (_, i) =>
      row("test-" + i + ".jpg", Buffer.concat([image, Buffer.from(String(i))])),
    );
    for (const width of [1, 32, 32, 1, 1, 32]) {
      const { s, c } = await setup(t);
      const start = performance.now();
      for (let i = 0; i < count; i += width) {
        if (width === 1) {
          const { data, meta } = rows[i];
          await c.upload(meta.name, data, meta);
        } else await batch(c, rows.slice(i, i + width));
      }
      const ms = Math.round(performance.now() - start);
      console.log(
        "batch: width %d, %d originals, %d upload requests, %d ms",
        width,
        count,
        width === 1 ? count * 3 : count / width,
        ms,
      );
      assert.equal((await c.api("list", { mode: "timeline" })).total, count);
      const index = await c.api("backupIndex");
      assert.deepEqual(
        new Set(index.items.map((i) => i.hash)),
        new Set(rows.map((r) => r.meta.sha256)),
      );
      await s.stop();
    }
  });
}
