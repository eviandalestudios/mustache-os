@echo off
rem MustacheOS helper: sideload/upgrade Yoto on the connected G7.
rem Double-click. Takes the newest yoto*.apk / .xapk / .apks / .apkm in Downloads.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0yoto-update.ps1" %*
echo.
pause
