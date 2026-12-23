"""Local Linux / QEMU smoke test. No shared data, accounts or LAN listener."""
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time
import urllib.parse


def copy_executable(src, dest):
    shutil.copyfile(src, dest)
    dest.chmod(0o700)
    return str(dest)


def main(tmp):
    binary = copy_executable(sys.argv[1], tmp / "qiyun")
    command = [binary]
    if len(sys.argv) == 3:
        command.insert(0, copy_executable(sys.argv[2], tmp / "emulator"))
    data = tmp / "data"
    password = secrets.token_hex(16)
    env = dict(PATH=os.environ["PATH"], QIYUN_BIND="127.0.0.1:0", QIYUN_DATA=str(data),
               QIYUN_ADMIN="admin", QIYUN_PASSWORD=password, QIYUN_POOLS="{}",
               QIYUN_PROFILE="router", TOKIO_WORKER_THREADS="2")
    image = Path("web/cover.jpg").read_bytes()
    files = [image + str(i).encode() for i in range(32)]
    manifest = json.dumps([dict(name=f"图{i}.jpg", folders=["Phone", "Camera"],
                                size=len(buf), sha256=hashlib.sha256(buf).hexdigest())
                           for i, buf in enumerate(files)]).encode()
    frame = struct.pack(">I", len(manifest)) + manifest + b"".join(files)
    headers = {"X-Qiyun": "1"}
    for run in range(2):
        p = subprocess.Popen(command, env=env, stdout=subprocess.PIPE, text=True)
        try:
            url = next(line.split()[1] for line in p.stdout if "http://" in line)
            addr = urllib.parse.urlsplit(url)
            assert addr.hostname == "127.0.0.1"
            http = http_client(addr)

            def call(action, **fields):
                h = dict(headers)
                if action == "batch":
                    http.request("PUT", "/batch", body=frame, headers=h)
                else:
                    h["Content-Type"] = "application/json"
                    http.request("POST", "/api", json.dumps(dict(action=action, **fields)), h)
                response = http.getresponse()
                body = response.read()
                assert response.status == 200, (action, response.status, body[:100])
                return json.loads(body)

            if not run:
                token = call("login", name="admin", password=password, device="test")["token"]
                headers["Authorization"] = "Bearer " + token
                profile = call("me")
                assert profile["batchV1"] and profile["batchLiveV1"]
                pending = call("begin", name="movie.mp4", size=10)["id"]
                http.request("PUT", f"/chunk/{pending}?offset=0", b"old", headers)
                assert json.loads(http.getresponse().read())["offset"] == 3
            ack = call("batch")["items"]
            assert len(ack) == len(files) and all(item["existing"] == bool(run) for item in ack)
            assert len(call("backupIndex")["items"]) == 32
            for i, buf in enumerate(files):
                assert (data / "admin" / "Phone" / "Camera" / f"图{i}.jpg").read_bytes() == buf
            stage = data / ".qiyun" / "batches"
            assert not list(stage.iterdir())
            if not run:
                # Terminate after a complete first batch, while its retry is
                # still streaming. A separate unfinished chunk must survive.
                with socket.create_connection((addr.hostname, addr.port), timeout=10) as sock:
                    sock.sendall((f"PUT /batch HTTP/1.1\r\nHost: 127.0.0.1:{addr.port}\r\n"
                                  f"X-Qiyun: 1\r\nAuthorization: Bearer {token}\r\n"
                                  f"Content-Length: {len(frame)}\r\n\r\n").encode() + frame[:350000])
                    for _ in range(100):
                        if len(list(stage.iterdir())) >= 2:
                            break
                        time.sleep(.1)
                    assert len(list(stage.iterdir())) >= 2
                    assert call("status", id=pending)["offset"] == 3
                    p.kill()
                    p.wait(timeout=10)
            else:
                assert call("status", id=pending)["offset"] == 3
                for _ in range(200):
                    page = call("list", mode="timeline")
                    if page["total"] == 32 and all((r.get("meta") or {}).get("width") for r in page["items"]):
                        break
                    time.sleep(.1)
                else:
                    raise AssertionError("EXIF queue did not recover")
                if os.environ.get("QY_IOS_FIXTURE"):
                    frame = (Path(os.environ["QY_IOS_FIXTURE"]) / "ios.batch").read_bytes()
                    pair = call("batch")["items"]
                    assert len(pair) == 2
                    assert all(row["existing"] for row in call("batch")["items"])
                    rows = call("list", mode="timeline")["items"]
                    still = next(f for f in rows if f["id"] == pair[0]["id"])
                    assert still["motionId"] == pair[1]["id"]
                    print("Swift Live Photo frame, link and replay passed")
            http.close()
        finally:
            if p.poll() is None:
                p.kill()
                p.wait(timeout=10)
    subprocess.run([*command, "--verify"], env=env, check=True, timeout=90)
    print("Linux batch, forced exit, legacy offset, replay, EXIF and verify passed")


def http_client(addr):
    return http.client.HTTPConnection(addr.hostname, addr.port, timeout=45)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as root:
        main(Path(root))
