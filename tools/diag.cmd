@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0diag.ps1"
type "%~dp0diag.log"
pause
