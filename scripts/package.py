"""Package only explicit source files and release artifacts; never include local state."""
from pathlib import Path
import hashlib, io, json, os, shutil, subprocess, tarfile, zipfile

base = Path(__file__).resolve().parents[1]
os.chdir(base)
dist = Path("dist")
release = Path("release/4.2.2")
release.mkdir(exist_ok=True,parents=True)
version = "qiyun-4.2.2"
def files(*dirs):
    return {p.as_posix():p.read_bytes() for d in dirs for p in Path(d).rglob("*")
            if p.is_file() and not p.is_symlink() and not {".qiyun-tools","__pycache__", ".gradle", "build"}.intersection(p.parts)
            and p.name != "local.properties"
            and p.suffix in (".gradle",".properties",".rs",".sql",".java",".xml",".js",".css",".html",".mjs",".jpg",
                ".webp",".mp4",".webmanifest",".svg",".ico",".rc",".cjs",".md",".txt",".py",".ps1",".png",".cmd",".LICENSE",".yaml",".service",".toml","")}

def archive(name, entries):
    target=release/(version+"-"+name+".zip")
    with zipfile.ZipFile(target,"w",compression=zipfile.ZIP_DEFLATED,compresslevel=9) as z:
        for key,value in sorted(entries.items()):
            z.writestr(key,value)
    with zipfile.ZipFile(target) as z:
        assert z.testzip() is None
        assert set(z.namelist())==set(entries)
    return target

def notices():
    packages={}
    for platform in ["x86_64-pc-windows-msvc","aarch64-unknown-linux-musl"]:
        metadata=json.loads(subprocess.check_output(["cargo","metadata","--format-version","1",
                            "--filter-platform",platform,"--offline","--locked"]))
        for p in metadata["packages"]:
            if p["source"]:
                packages[p["id"]]=p
    texts=[name+"\n"+Path("web/"+path+".LICENSE").read_text(encoding="utf8")
           for name,path in (("Vidstack","vidstack"),("Lucide","lucide"),("fflate","fflate"),("world-atlas","map"))]
    texts += ["Map data: Natural Earth (public domain) https://www.naturalearthdata.com/",
              "Cover and test photography: Unsplash https://unsplash.com/license",
              "Cover: https://images.unsplash.com/photo-1519681393784-d120267933ba"]
    texts.append("ZXing Android Embedded (JourneyApps), ZXing Core, AndroidX Media3, ViewPager, OkHttp, Okio, Kotlin, Guava (Apache-2.0)\n"+
                 Path("android/Apache-2.0.LICENSE").read_text(encoding="utf8"))
    for key,p in sorted(packages.items()):
        root=Path(p["manifest_path"]).parent
        texts.append(f'{p["name"]} {p["version"]}  {p["license"]}  {p["repository"] or ""}')
        for item in sorted(root.iterdir()):
            if item.is_file() and item.name.upper().startswith(("LICENSE","LICENCE","COPYING","NOTICE")):
                texts.append(item.read_text(encoding="utf8",errors="replace"))
    return "\n\n".join(texts).encode()

common=files("docs")
common["setup-tools.py"]=Path("deploy/setup-tools.py").read_bytes()
for doc in ("README.md","README.zh-CN.md","LICENSE","NOTICE.md"):
    common[doc]=Path(doc).read_bytes()
common["先读我.txt"]=Path("deploy/先读我.txt").read_bytes()
common["THIRD-PARTY.txt"]=notices()
common["qiyun-android.apk"]=(dist/"qiyun-android.apk").read_bytes()
windows={**common,"qiyun.exe":Path(os.environ.get("QIYUN_WINDOWS_EXE",dist/"qiyun.exe")).read_bytes()}
for key in ("Start.cmd","Verify.cmd"):
    b=Path("deploy",key).read_text(encoding="utf8").replace("\n","\r\n").encode()
    windows[key]=b
    (dist/key).write_bytes(b)
win=archive("windows-x64",windows)

linux={**common,"qiyun-amd64":(dist/"qiyun-linux-x86_64").read_bytes(),
       "qiyun-arm64":(dist/"qiyun-linux-aarch64").read_bytes()}
for key in ["Dockerfile",".dockerignore","compose.yaml","openwrt-init","qiyun.service"]:
    linux[key]=Path("deploy",key).read_bytes().replace(b"\r\n",b"\n")
lin=release/(version+"-linux.tar.gz")
with tarfile.open(lin,"w:gz") as t:
    for key,value in sorted(linux.items()):
        info=tarfile.TarInfo(key)
        info.mode=0o755 if key in ("qiyun-amd64","qiyun-arm64","openwrt-init") else 0o644
        info.size=len(value)
        t.addfile(info,io.BytesIO(value))
with tarfile.open(lin) as t:
    assert all(t.extractfile(k).read()==b for k,b in linux.items())
source=files("brand","android","deploy","scripts","src","web","docs","tests",".cargo")
source["web/en.json"]=Path("web/en.json").read_bytes()
for key in ["build.rs","Cargo.lock","Cargo.toml","package.json","package-lock.json",".gitignore",".gitattributes","README.md","README.zh-CN.md","LICENSE","NOTICE.md"]:
    source[key]=Path(key).read_bytes()
src=archive("source",source)
apk=release/"qiyun-android.apk"
shutil.copyfile(dist/apk.name,apk)
icons=archive("icons", {key: source[key] for key in (
    "brand/qiyun.svg","brand/morning.svg","web/morning.png","web/symbol.png","android/res/values/theme.xml",
    "brand/qiyun-master.png","brand/qiyun-512.png","brand/README.md",
    "web/favicon.ico","web/qiyun.png","android/res/drawable/qiyun_mono.xml",
    "android/res/drawable-nodpi/qiyun_front.png","android/res/drawable-nodpi/qiyun_mark.png",
    "android/res/mipmap-anydpi-v26/ic_launcher.xml","android/res/mipmap-anydpi-v33/ic_launcher.xml",
    "android/res/mipmap-xxxhdpi/ic_launcher.png")})
# Never pick up development screenshots, temporary QR codes or test captures.
gallery={Path(key).name:value for key,value in common.items()
         if key.startswith("docs/showcase/") and key.endswith((".jpg",".png"))}
shots=archive("android-ui",{name:value for name,value in gallery.items() if name.startswith("android-")})
ui=archive("all-ui",gallery)

def router_archive(arch):
    target=release/(version+"-router-"+arch+".tar.gz")
    payload={"qiyun":linux["qiyun-"+arch],"openwrt-init":linux["openwrt-init"],
             "run-router":Path("deploy/run-router").read_bytes().replace(b"\r\n",b"\n"),
             "README.md":common["docs/路由器轻量部署.md"],"LICENSE":common["LICENSE"],"THIRD-PARTY.txt":common["THIRD-PARTY.txt"]}
    with tarfile.open(target,"w:gz") as t:
        for key,data in payload.items():
            info=tarfile.TarInfo(key)
            info.mode=0o755 if key in ("qiyun","openwrt-init","run-router") else 0o644
            info.size=len(data)
            t.addfile(info,io.BytesIO(data))
    with tarfile.open(target) as t:
        assert all(t.extractfile(k).read()==b for k,b in payload.items())
    return target

artifacts=[win,lin,src,apk,icons,shots,ui,router_archive("arm64"),router_archive("amd64")]
with (release/"SHA256SUMS.txt").open("w",encoding="ascii",newline="\n") as fp:
    for path in artifacts:
        fp.write(hashlib.sha256(path.read_bytes()).hexdigest()+"  "+path.name+"\n")
        print(path,path.stat().st_size)


