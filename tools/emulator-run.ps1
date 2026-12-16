# Starts the G7 AVD in the background.
. "$PSScriptRoot\sdk.ps1"
if (-not (Test-Path $EmulatorExe)) { throw "Emulator not installed. Run emulator-setup.ps1 (or install 'Android Emulator' in SDK Tools)." }
Start-Process $EmulatorExe -ArgumentList "-avd G7 -no-snapshot-load"
Write-Host "Emulator starting. Wait for the home screen, then run .\tools\provision.ps1"
