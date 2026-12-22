"""Linux x86_64 smoke measurement. Run at repo root after building dist/qiyun-linux-x86_64.
Generate the two baseline JPEGs from the supplied cover first:
node -e "const s=require('sharp');(async()=>{for(let w of [4000,8000])await s('web/cover.jpg').resize(w,w*3/4).jpeg({quality:82,progressive:false}).toFile('target/bench-'+w+'.jpg')})()"
No personal files are read.
"""
import json, os, secrets, shutil, subprocess, tempfile, urllib.request
from pathlib import Path


def measure(profile, side):
    with tempfile.TemporaryDirectory() as tmp:
        binary = shutil.copyfile("dist/qiyun-linux-x86_64", tmp + "/qiyun")
        os.chmod(binary, 0o700)
        password = secrets.token_hex(16)
        env = dict(os.environ, QIYUN_PROFILE=profile, QIYUN_DATA=tmp + "/data",
                   QIYUN_BIND="127.0.0.1:0", QIYUN_ADMIN="admin", QIYUN_PASSWORD=password,
                   QIYUN_POOLS="{}", QIYUN_SECURE="0")
        for key in ("QIYUN_PYTHON", "QIYUN_FFMPEG", "QIYUN_MODELS"):
            env.pop(key, None)
        pic = Path("target") / f"bench-{side}.jpg"
        raw = pic.read_bytes()
        p = subprocess.Popen([binary], env=env, stdout=subprocess.PIPE, text=True)
        try:
            url = next(line.split()[1] for line in p.stdout if "http://" in line)
            headers = {"X-Qiyun": "1"}

            def api(action, **values):
                req = urllib.request.Request(url + "/api", data=json.dumps(dict(action=action, **values)).encode(),
                                             headers={**headers, "Content-Type": "application/json"})
                return json.load(urllib.request.urlopen(req, timeout=30))

            def memory(field):
                status = Path(f"/proc/{p.pid}/status").read_text().splitlines()
                return round(int(next(x for x in status if x.startswith(field + ":")).split()[1]) / 1024, 1)

            idle = memory("VmRSS")
            headers["Authorization"] = "Bearer " + api("login", name="admin", password=password, device="bench")["token"]
            login = memory("VmHWM")
            key = api("begin", name="test.jpg", size=len(raw))["id"]
            for offset in range(0, len(raw), 1048576):
                req = urllib.request.Request(f"{url}/chunk/{key}?offset={offset}", method="PUT",
                                             headers=headers, data=raw[offset:offset+1048576])
                assert json.load(urllib.request.urlopen(req))["offset"] > offset
            api("finish", id=key)
            assert api("list", mode="timeline")["total"] == 1
            req = urllib.request.Request(url + "/thumb/" + key, headers=headers)
            with urllib.request.urlopen(req, timeout=45) as resp:
                assert resp.read().startswith(b"\xff\xd8")
            print(profile, side, "width, MiB: startup RSS", idle, "login peak", login,
                  "overall peak", memory("VmHWM"), "after thumb RSS", memory("VmRSS"), flush=True)
        finally:
            p.terminate()
            p.wait(timeout=10)


measure("full", 4000)
measure("router", 4000)
measure("router", 8000)

