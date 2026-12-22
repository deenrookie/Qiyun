"""Run from project root under Linux. Pass the path to qemu-aarch64-static if needed."""
import os, sys, tempfile, subprocess, json, urllib.request, hashlib, secrets, shutil

def smoke(arch, runner=()):
    with tempfile.TemporaryDirectory() as temp:
        binary = shutil.copyfile("dist/qiyun-linux-"+arch,temp+"/qiyun")
        os.chmod(binary,0o700)
        password = secrets.token_hex(16)
        env = dict(os.environ,QIYUN_DATA=temp+"/data",QIYUN_PASSWORD=password,
                   QIYUN_ADMIN="admin",QIYUN_BIND="127.0.0.1:0",TOKIO_WORKER_THREADS="2")
        p=subprocess.Popen([*runner,binary],env=env,stdout=subprocess.PIPE,text=True)
        try:
            for line in p.stdout:
                if "http://" in line:
                    url = line.split()[1]
                    break
            else:
                raise RuntimeError("boot failed")
            headers={"X-Qiyun":"1"}
            def api(action,**values):
                req=urllib.request.Request(url+"/api",data=json.dumps(dict(action=action,**values)).encode(),
                    headers={**headers,"Content-Type":"application/json"})
                return json.load(urllib.request.urlopen(req,timeout=25))
            headers["Authorization"]="Bearer "+api("login",name="admin",password=password,device="LinuxTest")["token"]
            profile=env.get("QIYUN_PROFILE","full")
            assert api("me")["profile"]==profile
            original=b'qiyun home storage'*10000
            file=api("begin",size=len(original),name="Linux.mp4")["id"]
            req=urllib.request.Request(url+"/chunk/"+file+"?offset=0",data=original,method="PUT",headers=headers)
            assert json.load(urllib.request.urlopen(req))["offset"]==len(original)
            assert api("finish",id=file)["sha256"]==hashlib.sha256(original).hexdigest()
            assert api("list")["items"][0]["id"]==file
            req=urllib.request.Request(url+"/file/"+file,headers={**headers,"Range":"bytes=2-99"})
            with urllib.request.urlopen(req) as r:
                assert r.status==206 and r.read()==original[2:100]
            native=temp+"/data/admin/Linux.mp4"
            assert open(native,"rb").read()==original
            os.rename(native,temp+"/data/admin/new.mp4")
            assert api("rescan")["moved"]==1
            assert api("list")["items"][0]["id"]==file
            api("trash",id=file)
            api("restore",id=file)
            if profile=="router":
                assert api("me")["media"]==dict(photo=False,video=False)
                assert api("stories")["stories"]==[]
                pic=open("web/cover.jpg","rb").read()
                photo=api("begin",size=len(pic),name="Linux.jpg")["id"]
                req=urllib.request.Request(url+"/chunk/"+photo+"?offset=0",data=pic,method="PUT",headers=headers)
                assert json.load(urllib.request.urlopen(req))["offset"]==len(pic)
                api("finish",id=photo)
                req=urllib.request.Request(url+"/thumb/"+photo,headers=headers)
                with urllib.request.urlopen(req) as r:
                    assert r.read(2)==bytes.fromhex("ffd8")
                print(arch,"router profile & JPEG thumbnail OK")
            print(arch,"login, upload, hash, list, range, rescan, trash and restore OK")
        finally:
            p.terminate()
            p.wait(timeout=10)
        subprocess.run([*runner,binary,"--verify"],env=env,check=True,timeout=15)

smoke("x86_64")
if len(sys.argv)>1:
    smoke("aarch64",[sys.argv[1]])

