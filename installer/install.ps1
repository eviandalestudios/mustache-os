# Mustache OS one-click installer (Windows). Started by "Install Mustache OS.cmd".
# Downloads Google's adb tools and the latest Mustache OS release, then runs provision.ps1.
# Nothing is installed on the PC outside %LOCALAPPDATA%\MustacheOS.
# (ASCII only on purpose: Windows PowerShell 5.1 reads BOM-less files as ANSI.)

$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$ProgressPreference = "SilentlyContinue"   # Invoke-WebRequest is very slow with the progress bar

$home_  = "$env:LOCALAPPDATA\MustacheOS"
$sdk    = "$home_\sdk"
$apk    = "$home_\MustacheOS.apk"
$ptUrl  = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
$apkUrl = "https://github.com/eviandalestudios/mustache-os/releases/latest/download/MustacheOS.apk"

function Say($m)  { Write-Host $m }
function Head($m) { Write-Host ""; Write-Host "== $m" -ForegroundColor Cyan }
function Pause-Exit([int]$code) { Write-Host ""; Read-Host "Press Enter to close"; exit $code }

Clear-Host
Write-Host "Mustache OS installer" -ForegroundColor Cyan
Say ""
Say "This turns an Android music player into a locked, kid-proof player."
Say "Before you start, the player must be:"
Say "  1. Freshly factory reset, set up WITHOUT signing in to a Google account."
Say "  2. Set to allow USB debugging (Settings > About > tap Build number 7 times,"
Say "     then Settings > Developer options > USB debugging). The HiFi Walker G7 has it on already."
Say "  3. Plugged into this PC with a data USB cable."
Say ""
Read-Host "Press Enter when the player is ready"

try {
    Head "Getting Google's Android tools (adb)"
    if (-not (Test-Path "$sdk\platform-tools\adb.exe")) {
        New-Item -ItemType Directory -Force $sdk | Out-Null
        Invoke-WebRequest $ptUrl -OutFile "$home_\platform-tools.zip" -UseBasicParsing
        Expand-Archive "$home_\platform-tools.zip" -DestinationPath $sdk -Force
        Remove-Item "$home_\platform-tools.zip"
    }
    Say "  [ok] adb ready."

    Head "Downloading the latest Mustache OS"
    Invoke-WebRequest $apkUrl -OutFile $apk -UseBasicParsing
    Say "  [ok] Downloaded."
} catch {
    Write-Host ""
    Write-Host "Download failed: $($_.Exception.Message)" -ForegroundColor Red
    Say "Check the PC's internet connection and run the installer again."
    Pause-Exit 1
}

Head "Waiting for the player"
$adb = "$sdk\platform-tools\adb.exe"
& $adb start-server 2>&1 | Out-Null
$seen = $false
for ($i = 0; $i -lt 60; $i++) {
    $lines = (& $adb devices 2>&1 | ForEach-Object { "$_" }) | Where-Object { $_ -match "^\S+\s+(device|unauthorized)$" }
    if ($lines -match "unauthorized") {
        if (-not $seen) { Say "  Look at the player: tap 'Always allow' on the USB debugging question."; $seen = $true }
    } elseif ($lines) { break }
    Start-Sleep -Seconds 2
}
if (-not $lines -or ($lines -match "unauthorized")) {
    Write-Host "  The player did not show up." -ForegroundColor Red
    Say "  Check the cable (some cables only charge) and that USB debugging is on, then run the installer again."
    Pause-Exit 1
}
Say "  [ok] Player found."

$env:ANDROID_HOME = $sdk
& powershell -NoProfile -ExecutionPolicy Bypass -File "$PSScriptRoot\tools\provision.ps1" -Apk $apk
$code = $LASTEXITCODE
Write-Host ""
if ($code -eq 0) {
    Write-Host "Done. Mustache OS is installed." -ForegroundColor Green
    Say "On the player: tap the top-right corner 5 times fast and choose a 6-digit grown-ups PIN."
    Say "Then use Setup mode to sign in to Spotify (see the guide on GitHub)."
} else {
    Write-Host "Setup stopped. The message above says why." -ForegroundColor Yellow
}
Pause-Exit $code
