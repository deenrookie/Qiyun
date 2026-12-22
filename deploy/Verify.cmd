@echo off
chcp 65001 >nul
setlocal
if /i "%~1"=="en" set "QIYUN_LANG=en"
cd /d "%~dp0"
if not defined QIYUN_DATA if exist "%~dp0data-path.txt" set /p "QIYUN_DATA="<"%~dp0data-path.txt"
if not defined QIYUN_DATA set "QIYUN_DATA=%~dp0data"
if /i "%QIYUN_LANG%"=="en" (echo Stop the server first. Verifying the database and originals may take a while.) else (echo 请先停止服务。正在校验数据库和原件，文件较多时需要较长时间。)
"%~dp0qiyun.exe" --verify
pause

