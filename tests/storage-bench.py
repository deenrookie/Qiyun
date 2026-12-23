"""Linux loopback A/B. Use two release executables, no existing data or network services."""
import hashlib
import http.client
import json
import math
import os
from pathlib import Path
import secrets
import shutil
import sqlite3
import statistics
import struct
import subprocess
import sys
import tempfile
import threading
import time
from urllib.parse import urlsplit

MIB = 1 << 20
clock = time.perf_counter


def sha(data):
    return hashlib.sha256(data).hexdigest()


def samples():
    jpg = Path("web/cover.jpg").read_bytes()
    def row(n, motion=False):
        data = (b"m" * (256 * 1024) if motion else jpg) + str(n).encode()
        meta = dict(name=f"photo-{n}." + ("mov" if motion else "jpg"),
                    size=len(data), folders=["iOS", "Photos"], sha256=sha(data))
        if motion:
            meta["paired"] = True
        return meta, data

    single = [row(i) for i in range(96)]
    batches = []
    for start in range(100, 196, 8):
        rows = [row(i, movie) for i in range(start, start+8) for movie in (False, True)]
        manifest = json.dumps([meta for meta, _ in rows]).encode()
        body = struct.pack(">I", len(manifest)) + manifest + b"".join(b for _, b in rows)
        batches.append((body, [m["sha256"] for m, _ in rows]))
    block = bytes(range(256)) * (4 * MIB // 256)
    h = hashlib.sha256()
    for _ in range(32):
        h.update(block)
    return single, batches, block, h.hexdigest()


def io(pid):
    return {k: int(v) for k, v in (line.split(":") for line in Path(f"/proc/{pid}/io").read_text().splitlines())}


def run(binary, root, sample):
    single, batches, block, digest = sample
    password = secrets.token_hex(16)
    env = dict(PATH=os.environ["PATH"], QIYUN_POOLS="{}", QIYUN_DATA=str(root),
               QIYUN_BIND="127.0.0.1:0", QIYUN_ADMIN="test", QIYUN_PASSWORD=password,
               QIYUN_PROFILE="router", TOKIO_WORKER_THREADS="2")
    p = subprocess.Popen([binary], env=env, stdout=subprocess.PIPE, text=True)
    try:
        addr = urlsplit(next(line.split()[1] for line in p.stdout if "http://" in line))
        assert addr.hostname == "127.0.0.1"
        headers = {"Content-Type": "application/json", "X-Qiyun": "1"}
        writer, reader = (http.client.HTTPConnection(addr.hostname, addr.port, timeout=35) for _ in range(2))

        def call(conn, path="/api", body=None, **args):
            if body is None:
                conn.request("POST", path, json.dumps(args), headers)
            else:
                conn.request("PUT", path, body, headers)
            res = conn.getresponse()
            buf = res.read()
            assert res.status == 200, (res.status, buf[:120])
            return json.loads(buf)

        token = call(writer, action="login", name="test", password=password, device="benchmark")["token"]
        headers["Authorization"] = "Bearer " + token
        assert call(writer, action="me")["profile"] == "router"
        results = {}

        def phase(name, upload):
            done = threading.Event()
            errors, times = [], []

            def browse():
                try:
                    while not done.is_set():
                        start = clock()
                        call(reader, action="list", mode="timeline")
                        times.append(1000 * (clock() - start))
                        done.wait(0.015)
                except Exception as e:
                    errors.append(e)

            before = io(p.pid)
            thread = threading.Thread(target=browse)
            thread.start()
            start = clock()
            try:
                upload()
                elapsed = clock()-start
            finally:
                done.set()
                thread.join()
            assert not errors and times, errors
            # Wait for deferred EXIF outside the upload timer; count its writes too.
            with sqlite3.connect(f"file:{root}/.qiyun/index.db?mode=ro", uri=True) as db:
                while db.execute("SELECT count(*) FROM batch_index").fetchone()[0]:
                    assert clock()-start < elapsed+40, "indexing stalled"
                    time.sleep(.05)
            db.close()
            after = io(p.pid)
            results[name] = dict(ms=round(1000*elapsed, 1), drainedMs=round(1000*(clock()-start), 1),
                browseP95=round(sorted(times)[math.ceil(len(times)*.95)-1], 2), browseMax=round(max(times), 2),
                writeMiB=round((after["write_bytes"]-before["write_bytes"])/MIB, 2),
                readCallsMiB=round((after["rchar"]-before["rchar"])/MIB, 2))

        def small():
            for meta, data in single:
                key = call(writer, action="begin", **meta)["id"]
                assert call(writer, f"/chunk/{key}?offset=0", data)["offset"] == len(data)
                assert call(writer, action="finish", id=key)["sha256"] == meta["sha256"]

        def live():
            for body, hashes in batches:
                ack = call(writer, "/batch", body)
                assert [e["sha256"] for e in ack["items"]] == hashes

        def movie():
            key = call(writer, action="begin", name="movie.mp4", size=32*len(block), sha256=digest)["id"]
            for i in range(32):
                offset = i*len(block)
                assert call(writer, f"/chunk/{key}?offset={offset}", block)["offset"] == offset + len(block)
            start = clock()
            assert call(writer, action="finish", id=key)["sha256"] == digest
            results["finishMs"] = round(1000*(clock()-start), 1)

        phase("single", small)
        phase("live", live)
        phase("video", movie)
        assert call(writer, action="list", mode="timeline")["total"] == 289
        reader.close()
        writer.close()
    finally:
        p.terminate()
        p.wait(timeout=20)
    subprocess.run([binary, "--verify"], env=env, check=True, timeout=60, stdout=subprocess.DEVNULL)
    return results


if __name__ == "__main__":
    assert len(sys.argv) == 3, "storage-bench.py BASELINE NEW"
    data = samples()
    with tempfile.TemporaryDirectory(dir="/tmp") as tmp:
        binaries = {}
        reports = {"before": [], "after": []}
        for label, path in zip(reports, sys.argv[1:]):
            target = Path(tmp) / label
            shutil.copyfile(path, target)
            target.chmod(0o700)
            binaries[label] = str(target)
        assert sha(Path(binaries["before"]).read_bytes()) != sha(Path(binaries["after"]).read_bytes())
        for i, label in enumerate(("before", "after", "after", "before", "before", "after")):
            result = run(binaries[label], Path(tmp)/f"run{i}", data)
            print(label, json.dumps(result), flush=True)
            reports[label].append(result)
        for label, runs in reports.items():
            for phase in ("single", "live", "video"):
                print(label, phase, {k:statistics.median(r[phase][k] for r in runs) for k in runs[0][phase]})
            print(label, "finishMs", statistics.median(r["finishMs"] for r in runs))
