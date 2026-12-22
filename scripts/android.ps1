$ErrorActionPreference='Stop'
if ($env:JAVA_HOME -like "*1.8*" -or -not $env:JAVA_HOME -or !(Test-Path "$env:JAVA_HOME\bin\javac.exe")) {$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'}
$sdk=if($env:ANDROID_HOME){$env:ANDROID_HOME}else{"$env:LOCALAPPDATA\Android\Sdk"}
$bt="$sdk\build-tools\34.0.0"
$j="$env:JAVA_HOME\bin"
$env:Path="$j;$env:Path"
function Invoke-AndroidBuildStep($exe) {
 & $exe @args
 if ($LASTEXITCODE -ne 0){throw "$exe failed: $LASTEXITCODE"}
}
$gradle=Get-Command gradle -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source -First 1
if(!$gradle){
 $gradle=(Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.4-*" -Recurse -Filter gradle.bat | Select-Object -First 1).FullName
}
if(!$gradle){throw "Install Gradle 8.4 and add it to PATH"}
$env:ANDROID_HOME=$sdk
$out=if($env:QIYUN_ANDROID_BUILD){[IO.Path]::GetFullPath($env:QIYUN_ANDROID_BUILD)}else{"$PWD\android\build"}
Invoke-AndroidBuildStep $gradle -p android "-PqiyunBuildDir=$out" assembleRelease --console=plain
New-Item -ItemType Directory -Force dist,.signing | Out-Null
$unsigned=Get-ChildItem "$out/outputs/apk/release/*-unsigned.apk" | Select-Object -First 1
if(!$unsigned){throw "Missing unsigned APK"}
$key='.signing\local.p12'
if(!(Test-Path $key)){
 [guid]::NewGuid().ToString('N') | Set-Content .signing\password -Encoding ascii
 Invoke-AndroidBuildStep "$j\keytool.exe" -genkeypair -alias qiyun -keystore $key "-storepass:file" .signing\password -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Qiyun Home Local Build"
}
Invoke-AndroidBuildStep "$bt\apksigner.bat" sign --ks $key --ks-pass file:.signing\password --out dist\qiyun-android.apk --v4-signing-enabled false $unsigned.FullName
Invoke-AndroidBuildStep "$bt\apksigner.bat" verify --verbose dist\qiyun-android.apk



