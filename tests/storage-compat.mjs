// QY_BASELINE=... SERVER=... node --test tests/storage-compat.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFile } from "node:fs/promises";
import { spawnSync } from "node:child_process";
import { server } from "./helpers.mjs";

test("upgrade and rollback reuse the same account, verified originals, and resumable prefix", async (t) => {
  const old = process.env.QY_BASELINE,
    current = process.env.SERVER;
  assert.ok(old && current && old !== current);
  const sha = (buf) => createHash("sha256").update(buf).digest("hex");
  assert.notEqual(sha(await readFile(old)), sha(await readFile(current)));
  t.after(() => {
    process.env.SERVER = current;
  });
  process.env.SERVER = old;
  const profile = { QIYUN_PROFILE: "router" };
  const s = await server(t, profile);
  const client = s.client();
  await client.login();
  const original = await readFile("web/cover.jpg");
  const movie = Buffer.alloc(3 * 1024 * 1024 + 77, 213);
  const copies = new Map();
  copies.set(
    await client.upload("before.jpg", original, { sha256: sha(original) }),
    original,
  );
  const begin = {
    name: "resume.mov",
    folders: ["iOS", "Photos"],
    size: movie.length,
    sha256: sha(movie),
  };
  const { id } = await client.api("begin", begin);
  const cut = 1 << 20;
  assert.ok((await client.chunk(id, 0, movie.subarray(0, cut))).ok);
  process.env.SERVER = current;
  await s.restart();
  const resumed = await client.api("begin", begin);
  assert.equal(resumed.id, id);
  assert.equal(resumed.offset, cut);
  assert.ok((await client.chunk(id, cut, movie.subarray(cut))).ok);
  assert.equal((await client.api("finish", { id })).sha256, begin.sha256);
  copies.set(id, movie);
  const more = Buffer.concat([original, Buffer.from("-after")]);
  copies.set(
    await client.upload("after.jpg", more, { sha256: sha(more) }),
    more,
  );
  const waiting = await client.api("begin", {
    name: "reverse.mov",
    size: movie.length,
    sha256: sha(movie),
  });
  assert.ok((await client.chunk(waiting.id, 0, movie.subarray(0, cut))).ok);
  for (const exe of [old, current]) {
    process.env.SERVER = exe;
    await s.restart();
    if (exe === old) {
      assert.equal(
        (await client.api("status", { id: waiting.id })).offset,
        cut,
      );
      assert.ok((await client.chunk(waiting.id, cut, movie.subarray(cut))).ok);
      assert.equal(
        (await client.api("finish", { id: waiting.id })).sha256,
        sha(movie),
      );
      copies.set(waiting.id, movie);
    }
    assert.equal(
      (await client.api("list", { mode: "timeline" })).total,
      copies.size,
    );
    for (const [key, bytes] of copies) {
      assert.deepEqual(
        Buffer.from(await (await client.raw("/file/" + key)).arrayBuffer()),
        bytes,
      );
    }
    await s.stop();
    const check = spawnSync(exe, ["--verify"], {
      env: {
        ...process.env,
        ...profile,
        QIYUN_DATA: s.data,
        QIYUN_POOLS: "{}",
      },
      timeout: 30000,
    });
    assert.equal(check.status, 0, check.stderr.toString());
  }
});
