// Run after tests/ios-live.swift has produced ios.batch from media-fixtures.py.
import { createHash } from "node:crypto";
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { server } from "./helpers.mjs";

const dir = process.env.QY_IOS_FIXTURE || "target/ios-live-fixtures";

test("Swift HEIC + MOV frame round trip through Rust", async (t) => {
  const [body, photo, video] = await Promise.all(
    ["ios.batch", "cloud.heic", "pair.mov"].map((file) =>
      readFile(join(dir, file)),
    ),
  );
  const s = await server(t, { QIYUN_PROFILE: "router" });
  const c = s.client();
  await c.login();
  assert.equal((await c.api("me")).batchLiveV1, true);
  async function upload() {
    const response = await c.raw("/batch", { method: "PUT", body });
    assert.equal(response.status, 200);
    const { items } = await response.json();
    assert.equal(items.length, 2);
    return items.map((f) => f.id);
  }
  const ids = await upload();
  if (process.env.QY_IOS_FRAME) {
    const frame = await readFile(process.env.QY_IOS_FRAME);
    const parts = [photo, video].map((raw, i) => {
      const data = Buffer.from(frame);
      data.write(ids[i], 0, 64, "ascii");
      data.write(
        createHash("sha256").update(raw).digest("hex"),
        64,
        64,
        "ascii",
      );
      return data;
    });
    assert.equal(
      (
        await c.raw("/thumb-batch", {
          method: "PUT",
          body: Buffer.concat(parts),
        })
      ).status,
      200,
    );
  }
  await s.restart();
  assert.deepEqual(await upload(), ids);
  const { items } = await c.api("list", { mode: "timeline" });
  assert.equal(items.length, 2);
  assert.equal(items.find((f) => f.id === ids[0]).motionId, ids[1]);
  for (const [i, expected] of [photo, video].entries()) {
    if (process.env.QY_IOS_FRAME) {
      const cover = await c.raw("/thumb/" + ids[i]);
      assert.equal(cover.status, 200);
      assert.equal(cover.headers.get("content-type"), "image/jpeg");
    }
    const response = await c.raw("/file/" + ids[i]);
    assert.equal(response.status, 200);
    assert.deepEqual(Buffer.from(await response.arrayBuffer()), expected);
  }
});

// Exclude fixture construction and login. Each subtest gets a fresh database.
if (process.env.QY_LIVE_BENCH === "1") {
  test("64 synthetic Live Photos, one serial sender", async (t) => {
    const samples = await Promise.all(
      ["cloud.heic", "pair.mov"].map((name) => readFile(join(dir, name))),
    );
    const files = Array.from({ length: 128 }, (_, i) => {
      const data = Buffer.concat([samples[i % 2], Buffer.from([i])]);
      const meta = {
        folders: ["iOS", "Photos"],
        name: "IMG_" + Math.floor(i / 2) + (i % 2 ? ".MOV" : ".HEIC"),
        modified: 1710806400,
        size: data.length,
        sha256: createHash("sha256").update(data).digest("hex"),
      };
      return { data, meta };
    });
    const bodies = [];
    for (let i = 0; i < files.length; i += 16) {
      const part = files.slice(i, i + 16);
      const meta = part.map(({ meta }, j) =>
        j % 2 ? { ...meta, paired: true } : meta,
      );
      const manifest = Buffer.from(JSON.stringify(meta));
      const prefix = Buffer.alloc(4);
      prefix.writeUInt32BE(manifest.length);
      bodies.push(
        Buffer.concat([prefix, manifest, ...part.map((f) => f.data)]),
      );
    }
    for (const mode of [
      "single",
      "batch",
      "batch",
      "single",
      "single",
      "batch",
    ]) {
      await t.test(mode, async (st) => {
        const service = await server(st, { QIYUN_PROFILE: "router" });
        const client = service.client();
        await client.login();
        const start = performance.now();
        const hashes = [];
        if (mode === "single") {
          for (const { data, meta } of files) {
            const { id } = await client.api("begin", meta);
            const res = await client.chunk(id, 0, data);
            assert.equal((await res.json()).offset, data.length);
            hashes.push((await client.api("finish", { id })).sha256);
          }
        } else {
          for (const body of bodies) {
            const res = await client.raw("/batch", { method: "PUT", body });
            assert.equal(res.status, 200);
            hashes.push(...(await res.json()).items.map((ack) => ack.sha256));
          }
        }
        st.diagnostic(
          mode + " elapsedMs=" + Math.round(performance.now() - start),
        );
        assert.deepEqual(
          hashes,
          files.map((f) => f.meta.sha256),
        );
        assert.equal(
          (await client.api("list", { mode: "timeline" })).total,
          files.length,
        );
      });
    }
  });
}
