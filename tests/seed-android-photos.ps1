# Run from the repository root against an empty disposable API 34 AVD.
$ErrorActionPreference = "Stop"
$adb = Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
function Invoke-PhotoTestDevice {
    & $adb -s emulator-5586 @args
    if ($LASTEXITCODE -ne 0) { throw "ADB command failed" }
}
if ((Invoke-PhotoTestDevice emu avd name | Select-Object -First 1).Trim() -cne "Local43" -or
    (Invoke-PhotoTestDevice shell getprop sys.boot_completed).Trim() -ne "1") {
    throw "Start the disposable Local43 emulator on port 5586 first."
}
Invoke-PhotoTestDevice shell 'test ! -e /sdcard/DCIM/QY9000 && test ! -e /data/local/tmp/q44-fixture.tar'
function Get-PhotoTestCount {
    $rows = Invoke-PhotoTestDevice shell "content query --uri content://media/external/images/media --projection _id"
    return @($rows | Where-Object { $_ -match '^Row: ' }).Count
}
if ((Get-PhotoTestCount) -ne 0) { throw "Use an empty emulator" }
New-Item -ItemType Directory -Force -Path target | Out-Null
node -e "require('sharp')('web/cover.jpg').resize(256).jpeg({quality:80}).toFile('target/q44-fixture.jpg')"
if ($LASTEXITCODE -ne 0) { throw "JPEG creation failed" }
@'
import hashlib, io, pathlib, tarfile, time

data = pathlib.Path('target/q44-fixture.jpg').read_bytes()
assert data.startswith(b'\xff\xd8')
now = int(time.time())
with tarfile.open('target/q44-fixture.tar', 'w') as t, open('target/q44-checks.txt', 'w') as checks:
    for i in range(9000):
        name = f'IMG_{i:05d}.jpg'
        info = tarfile.TarInfo('QY9000/' + name)
        # JPEG COM marker with four unique bytes, preserving identical display dimensions.
        payload = data[:2] + bytes.fromhex('fffe0006') + i.to_bytes(4, 'big') + data[2:]
        info.size = len(payload)
        info.mtime = now - i * 120
        checks.write(hashlib.sha256(payload).hexdigest() + ' ' + name + '\n')
        t.addfile(info, io.BytesIO(payload))
'@ | py -
if ($LASTEXITCODE -ne 0) { throw "Archive creation failed" }
Invoke-PhotoTestDevice push target/q44-fixture.tar /data/local/tmp/q44-fixture.tar
Invoke-PhotoTestDevice shell 'mkdir -p /sdcard/DCIM && tar -xf /data/local/tmp/q44-fixture.tar -C /sdcard/DCIM && content call --uri content://media --method scan_volume --arg external_primary'
for ($i = 0; $i -lt 120; $i++) {
    $count = Get-PhotoTestCount
    Write-Output "$count / 9000"
    if ($count -eq 9000) { return }
    Start-Sleep -Seconds 5
}
throw "MediaStore did not finish scanning the fixture album"
