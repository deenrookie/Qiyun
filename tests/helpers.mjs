import { spawn } from "node:child_process";
import { mkdir, mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
export async function server(t, options = {}) {
  await mkdir("screens", { recursive: true });
  const data = await mkdtemp(join(tmpdir(), "qiyun-")),
    password = randomUUID();
  let child, url;
  async function stop() {
    if (child?.exitCode === null && !child.killed) {
      child.kill();
      await once(child, "exit");
    }
  }
  async function restart() {
    await stop();
    child = spawn(process.env.SERVER || "target/release/qiyun", [], {
      env: {
        ...process.env,
        QIYUN_POOLS: "{}",
        ...options,
        QIYUN_BIND: "127.0.0.1:0",
        QIYUN_ADMIN: "admin",
        QIYUN_PASSWORD: password,
        QIYUN_DATA: data,
        QIYUN_SECURE: "0",
      },
      stdio: ["ignore", "pipe", "inherit"],
    });
    for await (const buf of child.stdout) {
      const address = buf.toString().match(/http:\/\/127.0.0.1:\d+/);
      if (address) {
        url = address[0];
        return;
      }
    }
    throw Error("启动失败");
  }
  t.after(async () => {
    await stop();
    await rm(data, { recursive: true, force: true, maxRetries: 3 });
  });
  await restart();
  function client() {
    let headers = { "X-Qiyun": "1" };
    const raw = (path, options = {}) =>
      fetch(url + path, {
        ...options,
        headers: { ...headers, ...options.headers },
      });
    async function api(action, arg = {}) {
      const res = await raw("/api", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ action, ...arg }),
      });
      const out = await res.json();
      if (!res.ok) throw Error(out.error);
      if (action === "login" && out.token)
        headers.Authorization = "Bearer " + out.token;
      return out;
    }
    const chunk = async (id, offset, body) =>
      raw("/chunk/" + id + "?offset=" + offset, { method: "PUT", body });
    const upload = async (name, body, args = {}) => {
      const { id } = await api("begin", { name, size: body.length, ...args });
      if (body.length && !(await chunk(id, 0, body)).ok)
        throw Error("分块失败");
      await api("finish", { id });
      return id;
    };
    return {
      api,
      raw,
      chunk,
      upload,
      login: (name = "admin") =>
        api("login", { name, password, device: "Test" }),
    };
  }
  return { client, restart, password, url, data, stop };
}
