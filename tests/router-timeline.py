"""Linux scratch-container regression. Pass the static server and optional static QEMU."""
import json
import os
from pathlib import Path
import secrets
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
import urllib.request


def run(root, arm, password, seeded):
    # Private user + mount namespaces. No host mounts are changed.
    cmd = ["unshare", "-Ur", "--mount", "sh", "-ec", """
        mount --bind "$1" "$1"
        mount --bind "$1/data" "$1/data"
        mount -o remount,ro,bind "$1"
        exec chroot "$@"
    """, "sh", str(root)]
    if arm:
        cmd.append("/arm")
    cmd.append("/qiyun")
    env = dict(PATH=os.environ["PATH"], QIYUN_BIND="127.0.0.1:0", QIYUN_DATA="/data",
               QIYUN_PASSWORD=password, QIYUN_PROFILE="router")
    p = subprocess.Popen(cmd, env=env, stdout=subprocess.PIPE, text=True)
    try:
        url = next(line.split()[1] for line in p.stdout if "http://127." in line)
        headers = {"Content-Type": "application/json", "X-Qiyun": "1"}
        def api(action, **kwargs):
            req = urllib.request.Request(url + "/api", data=json.dumps(dict(action=action, **kwargs)).encode(),
                                         headers=headers)
            with urllib.request.urlopen(req, timeout=40) as r:
                return json.load(r)
        token = api("login", name="admin", password=password, device="loopback")["token"]
        headers["Authorization"] = "Bearer " + token
        if not seeded:
            assert api("list", mode="timeline", sort="shot")["total"] == 0
            return
        assert not (root / "tmp").exists()
        for offset in (0, 200, 8800):
            start = time.monotonic()
            page = api("list", mode="timeline", sort="shot", skip=offset)
            assert page["total"] == 9000 and len(page["items"]) == 200
            assert [int(row["id"], 16) for row in page["items"]] == list(range(9000-offset, 8800-offset, -1))
            print("timeline", offset, "ms", round(1000*(time.monotonic()-start)), flush=True)
        assert api("list", mode="timeline", period="2023-12", utcMinutes=480, sort="shot")["total"] == 744
        assert api("list", mode="timeline", search="photo9000.")["total"] == 1
        assert api("calendar", mode="timeline", today="2026-12-24")["total"] == 9000
        # A large, unpaged folder picker also forces the VFS to spill sort data.
        assert len(api("list", mode="folders", sort="name")["items"]) == 6000
        assert (root / "data/.qiyun/tmp").stat().st_mode & 0o777 == 0o700
    finally:
        p.terminate()
        try:
            p.wait(5)
        except subprocess.TimeoutExpired:
            p.kill()
            p.wait()


with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    arm = len(sys.argv) == 3
    for name, binary in zip(("qiyun", "arm"), sys.argv[1:]):
        shutil.copyfile(binary, root / name)
        (root / name).chmod(0o755)
    (root / "data").mkdir()
    password = secrets.token_hex(16)
    run(root, arm, password, False)
    db = root / "data/.qiyun/index.db"
    c = sqlite3.connect(db)
    with c:
        c.executemany("INSERT INTO files(id,uid,parent,name,kind,size,created,hash) VALUES(?,1,'',?,'image',4096,?,?)",
                      [(f"{i:064x}", f"photo{i}.HEIC", 1700000000+i*3600, f"{i:064x}") for i in range(1,9001)])
        c.executemany("INSERT INTO details(file,meta,shot) VALUES(?,?,?)",
                      [(f"{i:064x}", '{"width":4000,"height":3000}', 1700000000+i*3600) for i in range(1,9001)])
        c.executemany("INSERT INTO files(id,uid,parent,name,kind,size,created) VALUES(?,1,'',?,'folder',0,1)",
                      [(f"{i:064x}", f"folder{i}") for i in range(10001,16001)])
    c.close()
    run(root, arm, password, True)
    c = sqlite3.connect(db)
    assert c.execute("PRAGMA integrity_check").fetchone() == ("ok",)
    assert c.execute("SELECT count(*) FROM files WHERE ready=1").fetchone() == (15000,)
    c.close()
    print("Read-only root, 9,000 photos, 6,000 folders and database integrity passed")
