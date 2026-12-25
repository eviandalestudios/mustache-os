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

# The key every Mustache OS release is signed with (SHA-256 of its certificate). A download signed
# with anything else is not installed. If you publish your own build, put your own key's value here.
$signedBy = "f0b56082643e742e5101d933247fb5177706cb0282a870a8db90940efa45142a"

# Who signed an APK: the SHA-256 of the first certificate in its APK Signing Block (scheme v3, else v2).
# Returns $null when there is none. Android checks the signature itself when it installs.
function Get-ApkSigner([string]$path) {
    try {
        $b = [IO.File]::ReadAllBytes($path)
        $eocd = -1
        for ($i = $b.Length - 22; $i -ge [Math]::Max(0, $b.Length - 65557); $i--) {
            if ($b[$i] -eq 0x50 -and $b[$i + 1] -eq 0x4B -and $b[$i + 2] -eq 5 -and $b[$i + 3] -eq 6) { $eocd = $i; break }
        }
        if ($eocd -lt 0) { return $null }
        $dir = [long][BitConverter]::ToUInt32($b, $eocd + 16)
        if ($dir -lt 32 -or $dir -gt $b.Length) { return $null }
        if ([Text.Encoding]::ASCII.GetString($b, [int]($dir - 16), 16) -ne "APK Sig Block 42") { return $null }
        $size = [long][BitConverter]::ToUInt64($b, [int]($dir - 24))
        $at = $dir - $size
        $end = $dir - 24
        if ($at -lt 8) { return $null }
        $found = @{}
        while ($at + 12 -le $end) {
            $len = [long][BitConverter]::ToUInt64($b, [int]$at)
            $id = [BitConverter]::ToUInt32($b, [int]($at + 8)).ToString("x8")
            if ($len -lt 4 -or $at + 8 + $len -gt $end) { return $null }
            if ($id -eq "f05368c0" -or $id -eq "7109871a") {
                # signers > first signer > signed data > digests, then certificates > first certificate
                $p = [int]($at + 12)
                $digests = [long][BitConverter]::ToUInt32($b, $p + 12)
                $q = [long]$p + 16 + $digests
                if ($q + 8 -gt $at + 8 + $len) { return $null }
                $certLen = [long][BitConverter]::ToUInt32($b, [int]($q + 4))
                if ($certLen -lt 1 -or $q + 8 + $certLen -gt $at + 8 + $len) { return $null }
                $sha = [Security.Cryptography.SHA256]::Create()
                $hash = $sha.ComputeHash($b, [int]($q + 8), [int]$certLen)
                $found[$id] = -join ($hash | ForEach-Object { $_.ToString("x2") })
            }
            $at = $at + 8 + $len
        }
        if ($found["f05368c0"]) { return $found["f05368c0"] }
        return $found["7109871a"]
    } catch {
        return $null
    }
}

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

if ((Get-ApkSigner $apk) -ne $signedBy) {
    Remove-Item $apk -ErrorAction SilentlyContinue
    Write-Host ""
    Write-Host "The download is not signed with the Mustache OS key, so it was not installed." -ForegroundColor Red
    Say "Nothing on the player was changed. Run the installer again later. If it keeps happening,"
    Say "please report it: https://github.com/eviandalestudios/mustache-os/issues"
    Pause-Exit 1
}
Say "  [ok] Signed with the Mustache OS key."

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
