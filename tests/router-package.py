"""Run under Linux with an optional path to static QEMU for ARM64."""
import os, sys, tarfile, tempfile, subprocess, json, urllib.request, secrets
from pathlib import Path

def check(arch, runner):
    with tempfile.TemporaryDirectory() as temp:
        base = Path(temp)
        with tarfile.open("release/4.2.5/qiyun-4.2.5-router-" + arch + ".tar.gz") as package:
            names = package.getnames()
            assert set(names)=={"qiyun","openwrt-init","run-router","README.md","自适应媒体处理.md","THIRD-PARTY.txt","LICENSE"}
            for name in names:
                info=package.getmember(name)
                assert info.isfile()
                out=base/name
                out.write_bytes(package.extractfile(info).read())
                out.chmod(info.mode)
        env=dict(os.environ,QIYUN_PROFILE="full",QIYUN_DATA=temp+"/data",QIYUN_PASSWORD=secrets.token_hex(16),
                 QIYUN_ADMIN="admin",QIYUN_BIND="127.0.0.1:0",QIYUN_POOLS="{}")
        cmd=[str(base/"run-router")]
        assert subprocess.run(cmd,env=env,capture_output=True).returncode!=0
        (base/"data").mkdir()
        if runner:
            # Native shell, isolated user-mode CPU emulator for the packaged binary.
            import shlex
            (base/"qiyun").rename(base/"qiyun.bin")
            (base/"qiyun").write_text('#!/bin/sh\nexec '+shlex.quote(str(Path(runner).resolve()))+' "$0.bin" "$@"\n')
            (base/"qiyun").chmod(0o755)
        p=subprocess.Popen(cmd,env=env,stdout=subprocess.PIPE,text=True)
        try:
            url=next(line.split()[1] for line in p.stdout if "http://" in line)
            headers={"X-Qiyun":"1","Content-Type":"application/json"}
            def api(action, **values):
                req=urllib.request.Request(url+"/api",data=json.dumps(dict(action=action,**values)).encode(),headers=headers)
                return json.load(urllib.request.urlopen(req,timeout=20))
            headers["Authorization"]="Bearer "+api("login",name="admin",password=env["QIYUN_PASSWORD"],device="test")["token"]
            assert api("me")["profile"]=="router"
            print(arch,"wrapper, missing directory, login and profile OK")
        finally:
            p.terminate()
            p.wait(timeout=10)

check("amd64",None)
if len(sys.argv)>1:
    check("arm64",sys.argv[1])

