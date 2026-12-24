# Builds a new MustacheOS APK with an ever-increasing versionCode and installs it over the old one.
# Windows PowerShell 5.1.
#
# Usage:  .\tools\update.ps1 [-Release] [-NoBuild] [-Serial <serial>]
#   -Release   build/install the release APK (signed with keystore\mustacheos.jks) instead of debug
#   -NoBuild   skip gradle and install the APK that is already on disk
#   -Serial    pick a device when more than one is connected
# On the real G7 you must first enable USB debugging again: Maintenance > Allow USB debugging
# (then Settings > Developer options > USB debugging on). See INSTALL.md section 10.

param(
    [switch]$Release,
    [switch]$NoBuild,
    [string]$Serial = ""
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\device.ps1"

$pkg = "com.uskali.spotkiosk"
$root = (Resolve-Path "$PSScriptRoot\..").Path

# versionCode = minutes since 2026-01-01T00:00Z (always increases, fits in an int until ~year 5000)
$epoch = New-Object DateTime 2026, 1, 1, 0, 0, 0, ([DateTimeKind]::Utc)
$vc = [int][math]::Floor(((Get-Date).ToUniversalTime() - $epoch).TotalMinutes)
$task = if ($Release) { ":app:assembleRelease" } else { ":app:assembleDebug" }
$apk  = if ($Release) { "$root\app\build\outputs\apk\release\app-release.apk" } else { "$root\app\build\outputs\apk\debug\app-debug.apk" }

if (-not $NoBuild) {
    Step "Building $task (versionCode $vc)"
    & "$PSScriptRoot\build.ps1" "-PversionCode=$vc" $task
    if ($LASTEXITCODE -ne 0) { Die "Gradle build failed (exit code $LASTEXITCODE)." }
} else {
    Warn "-NoBuild: installing whatever APK is already on disk; its versionCode is whatever it was built with."
}
if (-not (Test-Path $apk)) {
    if ($Release) { Die "Release APK not found at $apk. Check that the release signing config and keystore\mustacheos.jks are in place." }
    Die "APK not found at $apk."
}
Ok "APK: $apk"

Step "Selecting device"
$serial = Select-Device -Serial $Serial
Ok "Using $serial"

$owners = Adb shell dpm list-owners
if ($owners -notmatch [regex]::Escape($pkg)) {
    Warn "MustacheOS is NOT device owner on this device. The update will install, but the kiosk will not be locked down. Run .\tools\provision.ps1 if that is unintended."
}

Step "Checking installed version"
$dump = Adb shell dumpsys package $pkg
$installed = $null
if ($dump -match 'versionCode=(\d+)') { $installed = [int64]$Matches[1] }
if ($null -eq $installed) {
    Warn "MustacheOS is not installed (or its version could not be read); installing fresh."
} else {
    Write-Host "  Installed versionCode: $installed"
    Write-Host "  New versionCode:       $vc  (only meaningful if built here; -NoBuild keeps the old one)"
    if (-not $NoBuild -and $installed -gt $vc) {
        Die "Installed versionCode $installed is higher than $vc; Android refuses downgrades. Check the PC clock, or factory reset the device."
    }
}

Step "Installing"
$out = Adb install -r -t $apk
if ($script:Rc -ne 0 -or $out -notmatch 'Success') {
    Explain-InstallFailure $out
    Die "adb install failed (exit code $script:Rc)."
}
Ok "Installed."

Step "Relaunching HOME"
Adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME | Out-Null
Ok "Done. Remember to turn USB debugging off again (Maintenance > Disable USB debugging)."
