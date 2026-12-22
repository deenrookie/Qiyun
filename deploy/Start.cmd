@echo off
chcp 65001 >nul
setlocal
if /i "%~1"=="en" set "QIYUN_LANG=en"
cd /d "%~dp0"
if not defined QIYUN_PYTHON if exist "%~dp0.qiyun-tools\Scripts\python.exe" set "QIYUN_PYTHON=%~dp0.qiyun-tools\Scripts\python.exe"
if not defined QIYUN_DATA if exist "%~dp0data-path.txt" set /p "QIYUN_DATA="<"%~dp0data-path.txt"
if not defined QIYUN_DATA set "QIYUN_DATA=%~dp0data"
if not defined QIYUN_MODELS if exist "%~dp0.qiyun-tools\models\clip.onnx" set "QIYUN_MODELS=%~dp0.qiyun-tools\models"
if /i "%QIYUN_LANG%"=="en" (
 echo Qiyun  ^|  Family Cloud
 echo For phone backups, choose your home LAN address. Select 0 for local access only.
 echo Default HTTP is unencrypted. Do not expose it to public networks.
 goto configured
)
echo 栖云  ^|  家庭云存储
echo.
echo 手机备份请选择与手机在同一家庭网络的地址。仅本机试用请选择 0。
echo 默认使用明文 HTTP，请勿在公共网络使用或映射公网端口。
echo.
:configured
if not defined QIYUN_BIND if exist "%~dp0lan-bind.txt" set /p "QIYUN_BIND="<"%~dp0lan-bind.txt"
if defined QIYUN_BIND goto start
powershell.exe -NoProfile -Command "$ips=@('127.0.0.1')+@(Get-NetIPAddress -AddressFamily IPv4 -AddressState Preferred | Where-Object { $_.IPAddress -match '^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)' } | ForEach-Object {$_.IPAddress} | Sort-Object -Unique); for($i=0;$i -lt $ips.Count;$i++){Write-Host ('['+$i+']  http://'+$ips[$i]+':8787')};$n=Read-Host 'Select IP number [0]'; if(!$n){$n='0'}; if($n -notmatch '^[0-9]+$' -or [int]$n -ge $ips.Count){Write-Error 'Invalid selection';exit 1};$env:QIYUN_BIND=$ips[[int]$n]+':8787'; & '.\qiyun.exe';exit $LASTEXITCODE"
goto done
:start
"%~dp0qiyun.exe"
:done
pause

