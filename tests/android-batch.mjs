// Explicitly opt in. Only install the two debug APKs on the disposable Local43 emulator.
import { test } from "node:test";
import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { server } from "./helpers.mjs";
import { readFileSync } from "node:fs";
import { once } from "node:events";
import ffmpeg from "ffmpeg-static";
import sharp from "sharp";
test("Android foreground queue, legacy offset, old and new uploads, only missing", async (t) => {
  const adb = (...args) =>
    execFileSync(
      join(process.env.ANDROID_HOME, "platform-tools", "adb"),
      ["-s", "emulator-5586", ...args],
      { encoding: "utf8", timeout: 90000 },
    );
  assert.equal(adb("emu", "avd", "name").split("\n")[0].trim(), "Local43");
  assert.equal(adb("shell", "getprop", "sys.boot_completed").trim(), "1");
  const dir = process.env.QIYUN_ANDROID_BUILD;
  for (const apk of [
    "debug/qiyun-debug.apk",
    "androidTest/debug/qiyun-debug-androidTest.apk",
  ]) {
    assert.match(
      adb("install", "-r", join(dir, "outputs", "apk", apk)),
      /Success/,
    );
  }
  const s = await server(t, { QIYUN_PROFILE: "router" });
  const photos = process.env.QY_ANDROID_PHOTOS;
  if (photos) {
    assert.ok(["9000", "preview"].includes(photos));
    const media = adb(
      "shell",
      "content",
      "query",
      "--uri",
      "content://media/external/images/media",
      "--projection",
      "relative_path:_display_name",
    )
      .trim()
      .split(/\r?\n/);
    assert.ok(
      media.length === 9000 &&
        media.every((row) =>
          /relative_path=DCIM\/QY9000\/, _display_name=IMG_\d{5}\.jpg$/.test(
            row,
          ),
        ),
      "Use only the seeded fixture album on Local43",
    );
    for (const permission of ["READ_MEDIA_IMAGES", "POST_NOTIFICATIONS"])
      adb(
        "shell",
        "pm",
        "grant",
        "cn.qiyun.home",
        "android.permission." + permission,
      );
    const proc = spawn(
      join(process.env.ANDROID_HOME, "platform-tools", "adb"),
      [
        "-s",
        "emulator-5586",
        "shell",
        "am",
        "instrument",
        "-w",
        "-e",
        "photos",
        photos,
        "-e",
        "port",
        new URL(s.url).port,
        "-e",
        "password",
        s.password,
        "cn.qiyun.home.test/cn.qiyun.home.BatchProbe",
      ],
      { timeout: 1200000 },
    );
    let output = "",
      captured = false,
      preparing = false,
      error;
    function screenshot(name) {
      adb("shell", "screencap", "-p", "/data/local/tmp/preview.png");
      adb("pull", "/data/local/tmp/preview.png", "target/q44-" + name + ".png");
    }
    proc.stdout.on("data", (chunk) => {
      output += chunk;
      console.log(chunk.toString().trim());
      if (
        photos === "preview" &&
        !captured &&
        output.includes("preview ready")
      ) {
        captured = true;
        try {
          screenshot("before");
          adb("shell", "uiautomator", "dump", "/data/local/tmp/q44-ui.xml");
          adb("pull", "/data/local/tmp/q44-ui.xml", "target/q44-ui.xml");
        } catch (e) {
          error = e;
        }
      }
      if (
        photos === "preview" &&
        !preparing &&
        output.includes("preview preparing")
      ) {
        preparing = true;
        try {
          screenshot("preparing");
        } catch (e) {
          error = e;
        }
      }
    });
    proc.stderr.on("data", (chunk) => console.log(chunk.toString().trim()));
    const [code] = await once(proc, "close");
    assert.equal(code, 0);
    assert.match(output, /BATCH_PROBE_OK/);
    const c = s.client();
    await c.login();
    if (photos === "preview") {
      if (error) throw error;
      assert.ok(captured && preparing);
      assert.match(output, /filter scope OK/);
      assert.equal((await c.api("list", { mode: "timeline" })).total, 0);
      return;
    }
    assert.equal((await c.api("list", { mode: "timeline" })).total, 9000);
    assert.deepEqual(await c.api("pending"), []);
    await s.stop();
    const db = new DatabaseSync(join(s.data, ".qiyun", "index.db"), {
      readOnly: true,
    });
    const expected = new Map(
      readFileSync("target/q44-checks.txt", "utf8")
        .trim()
        .split(/\r?\n/)
        .map((s) => s.split(" ")),
    );
    try {
      const rows = db
        .prepare("SELECT hash,name FROM files WHERE kind='image' AND ready=1")
        .all();
      assert.equal(rows.length, 9000);
      for (const r of rows) {
        assert.equal(expected.get(r.hash), r.name);
        expected.delete(r.hash);
      }
      assert.equal(expected.size, 0);
      console.log(
        "Verified all 9000 hashes and names. Batch requests:",
        db
          .prepare("SELECT count(*) AS n FROM events WHERE action='batch'")
          .get().n,
      );
    } finally {
      db.close();
    }
    const verified = execFileSync(process.env.SERVER, ["--verify"], {
      env: {
        ...process.env,
        QIYUN_DATA: s.data,
        QIYUN_POOLS: "{}",
        QIYUN_PROFILE: "router",
      },
      timeout: 120000,
    });
    console.log(verified.toString());
    return;
  }
  const movie = join(s.data, ".qiyun", "probe.mp4");
  execFileSync(ffmpeg, [
    "-loglevel",
    "error",
    "-f",
    "lavfi",
    "-i",
    "testsrc2=size=640x360:rate=20",
    "-t",
    "1",
    "-pix_fmt",
    "yuv420p",
    movie,
  ]);
  adb("push", movie, "/data/local/tmp/probe.mp4");
  adb(
    "shell",
    "run-as cn.qiyun.home sh -c 'cat /data/local/tmp/probe.mp4 > cache/poster.mp4'",
  );
  const output = adb(
    "shell",
    "am",
    "instrument",
    "-w",
    "-e",
    "port",
    new URL(s.url).port,
    "-e",
    "password",
    s.password,
    "cn.qiyun.home.test/cn.qiyun.home.BatchProbe",
  );
  assert.match(output, /BATCH_PROBE_OK/);
  const c = s.client();
  await c.login();
  const rows = await c.api("backupIndex");
  assert.equal(rows.items.length, 68);
  const media = (await c.api("list", { mode: "timeline" })).items;
  assert.equal(media.length, 3);
  for (const row of media) {
    const res = await c.raw("/thumb/" + row.id);
    assert.equal(res.status, 200, row.name);
    const info = await sharp(Buffer.from(await res.arrayBuffer())).metadata();
    assert.equal(info.format, "jpeg");
    assert.ok(info.width <= 320 && info.height <= 320);
  }
  assert.deepEqual(await c.api("pending"), []);
  await s.stop();
  const db = new DatabaseSync(join(s.data, ".qiyun", "index.db"), {
    readOnly: true,
  });
  try {
    const n = db
      .prepare("SELECT count(*) AS value FROM events WHERE action='batch'")
      .get().value;
    assert.equal(n, 4);
    for (let i = 0; i < 68; i++)
      if (![4, 5, 66].includes(i))
        assert.equal(
          db
            .prepare("SELECT size FROM files WHERE name=?")
            .get("sample-" + i + (i === 66 ? ".mp4" : ".txt")).size,
          i === 67 ? 4194305 : 1,
        );
  } finally {
    db.close();
  }
});
