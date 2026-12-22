$ErrorActionPreference='Stop'
New-Item -ItemType Directory -Force dist | Out-Null
foreach($arch in 'aarch64','x86_64'){
$target="${arch}-unknown-linux-musl"
Set-Content ".buildtools\$arch.cmd" "@echo off`r`npy `"%~dp0..\scripts\cc.py`" $arch-linux-musl %*" -Encoding ascii
Set-Content ".buildtools\ar.cmd" "@echo off`r`n`"%~dp0ziglang\zig.exe`" ar %*" -Encoding ascii
Set-Item "env:AR_${arch}_unknown_linux_musl" "$PWD\.buildtools\ar.cmd"
Set-Item "env:CC_${arch}_unknown_linux_musl" "$PWD\.buildtools\$arch.cmd"
Set-Item "env:CARGO_TARGET_$($arch.ToUpper())_UNKNOWN_LINUX_MUSL_LINKER" 'rust-lld'
cargo build --locked --release --target $target *> "$arch.log"
Get-Content "$arch.log" -Tail 12
if($LASTEXITCODE -ne 0){throw "Build failed for $target"}else{Copy-Item "target\$target\release\qiyun" "dist\qiyun-linux-$arch"}
}

