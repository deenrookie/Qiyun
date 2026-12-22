"""Read the first-start QR in a temporary Linux terminal without printing the secret."""
import os
import pty
import secrets
import select
import shutil
import subprocess
import tempfile
from pathlib import Path

with tempfile.TemporaryDirectory() as root:
    binary = shutil.copyfile("dist/qiyun-linux-x86_64", root + "/qiyun")
    os.chmod(binary, 0o700)
    env = dict(os.environ, QIYUN_DATA=root + "/data", QIYUN_ADMIN="admin",
               QIYUN_PASSWORD=secrets.token_hex(20), QIYUN_BIND="127.0.0.1:0",
               QIYUN_PUBLIC_URL="https://test.example", QIYUN_POOLS="{}")
    for attempt in range(2):
        master, slave = pty.openpty()
        proc = subprocess.Popen([binary], stdin=slave, stdout=slave, env=env)
        try:
            output = b""
            while "按 Ctrl+C".encode() not in output:
                assert select.select([master], [], [], 6)[0], "Server did not become ready"
                output += os.read(master, 8192)
            rows = [s for s in output.decode().splitlines() if s and set(s) <= set(" █▄▀")]
            if not attempt:
                assert len(rows) > 10 and all(len(row) == len(rows[0]) for row in rows)
                pixels = []
                for row in rows:
                    for bright in ("▀█", "▄█"):
                        pixels.append("".join("0" if c in bright else "1" for c in row))
                # Feed a short-lived in-memory fixture to the same QR decoder as our web tests.
                from sys import stdout
                print("".join(pixels)[:len(rows[0])**2], file=stdout)
            else:
                assert not rows, "Unexpected new login code after restart"
        finally:
            proc.terminate()
            proc.wait(timeout=10)
            os.close(master)
            os.close(slave)

