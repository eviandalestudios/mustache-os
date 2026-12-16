# Creates an AVD that approximates the HiFi Walker G7: 4" 480x800 portrait, API 33, Play Store image
# (Play Store image so you can actually sign into Spotify on the emulator).
#
# Usage: .\tools\emulator-setup.ps1        then        .\tools\emulator-run.ps1
#
# NOTE: a Play-Store AVD cannot be made device-owner by adb once a Google account
# exists on it. Provision FIRST (provision.ps1), THEN sign in to Play and install
# Spotify. The launcher allow-lists Spotify by package name, so that order is fine.

$ErrorActionPreference = "Stop"
. "$PSScriptRoot\sdk.ps1"
Require-CmdlineTools

$image = "system-images;android-33;google_apis_playstore;x86_64"

Write-Host "== installing $image + emulator (this downloads ~1.5 GB the first time)"
& $SdkMgr $image "platform-tools" "emulator"

Write-Host "== creating AVD 'G7'"
"no" | & $AvdMgr create avd -n G7 -k $image -d "pixel" --force

$ini = "$env:USERPROFILE\.android\avd\G7.avd\config.ini"
$cfg = Get-Content $ini | Where-Object { $_ -notmatch '^(hw\.lcd\.(width|height|density)|hw\.ramSize|hw\.keyboard|hw\.mainKeys)=' }
$cfg += @(
    "hw.lcd.width=480",
    "hw.lcd.height=800",
    "hw.lcd.density=240",
    "hw.ramSize=3072",
    "hw.keyboard=yes",
    "hw.mainKeys=no"
)
Set-Content $ini $cfg
Write-Host "AVD 'G7' ready. Start it with:  .\tools\emulator-run.ps1"
