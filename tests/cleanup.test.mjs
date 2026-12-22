import { test } from "node:test";
import assert from "node:assert/strict";
import { server } from "./helpers.mjs";
import { createHash } from "node:crypto";
import { join } from "node:path";
import { writeFile, unlink } from "node:fs/promises";

test("释放空间仅认可当前账号中仍可读取且摘要一致的完整原件", async (t) => {
  const { client, password, data } = await server(t);
  const a = client(),
    b = client();
  await a.login();
  await a.api("createUser", { name: "family", password });
  await b.login("family");
  const buf = Buffer.from("original");
  const id = await a.upload("photo.jpg", buf);
  const file = join(data, "admin", "photo.jpg");
  const row = {
    id,
    hash: createHash("sha256").update(buf).digest("hex"),
    size: buf.length,
  };
  const check = async (c, copies = [row]) =>
    (await c.api("verifiedCopies", { copies })).verified;
  assert.deepEqual(await check(a), [id]);
  await a.api("share", { id, on: true });
  assert.deepEqual(await check(b), []);
  assert.deepEqual(
    await check(a, [
      { ...row, size: 9 },
      { ...row, hash: "a".repeat(64) },
    ]),
    [],
  );
  await assert.rejects(check(a, Array(65).fill(row)));
  await a.api("trash", { id });
  assert.deepEqual(await check(a), []);
  await a.api("restore", { id });
  await writeFile(file, "altered!");
  assert.deepEqual(await check(a), []);
  await unlink(file);
  assert.deepEqual(await check(a), []);
});
