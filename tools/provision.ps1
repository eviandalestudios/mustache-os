# MustacheOS provisioning - Windows PowerShell 5.1
# Installs the app and makes it device owner + HOME on the G7 (or an emulator with -Emulator).
# Idempotent: safe to re-run.
#
# Prereqs on the target: fresh / factory-reset, ONE user, NO accounts (Google or vendor),
# Developer options > USB debugging ON and the RSA prompt accepted. See INSTALL.md.
#
# Usage:
#   .\tools\provision.ps1 -DryRunHide      # list what the kiosk will hide, then exit
#   .\tools\provision.ps1                  # provision the connected G7
#   .\tools\provision.ps1 -Emulator        # provision a running emulator
#   .\tools\provision.ps1 -Unprovision     # try to remove device owner
#   [-Apk path\to\app.apk] [-Serial <serial>]

param(
    [string]$Apk    = "$PSScriptRoot\..\app\build\outputs\apk\debug\app-debug.apk",
    [string]$Serial = "",
    [switch]$Emulator,
    [switch]$Unprovision,
    [switch]$DryRunHide
)
$ErrorActionPreference = "Stop"
$useEmu = [bool]$Emulator
. "$PSScriptRoot\device.ps1"

$pkg     = "com.uskali.spotkiosk"
$admin   = "$pkg/.AdminReceiver"
$spotify = "com.spotify.music"

Step "Selecting device"
$serial = Select-Device -Serial $Serial -AllowEmulator:$useEmu
Ok "Using $serial"

# ---- Device info ------------------------------------------------------------
$model  = (Adb shell getprop ro.product.model).Trim()
$rel    = (Adb shell getprop ro.build.version.release).Trim()
$apiStr = (Adb shell getprop ro.build.version.sdk).Trim()
Write-Host "  Model:   $model"
Write-Host "  Android: $rel"
Write-Host "  API:     $apiStr"
if ($apiStr -notmatch '^\d+$') { Die "Could not read the Android API level (got '$apiStr'). Is the device unlocked and connected?" }
$api = [int]$apiStr
if ($api -lt 28) { Die "Android API $api is too old. MustacheOS needs API 28 (Android 9) or newer." }
if ($api -lt 30) { Warn "API is $api. Fine for the G7 (Android 9): force-stop protection and forced location-on are skipped on < API 30." }

# ---- Dry run: what would the kiosk hide? ------------------------------------
if ($DryRunHide) {
    Step "User-installed packages (pm list packages -3)"
    $third = (Adb shell pm list packages -3) -split "`n" | ForEach-Object { ($_ -replace '^package:', '').Trim() } | Where-Object { $_ } | Sort-Object
    $third | ForEach-Object { Write-Host "  $_" }
    if (-not $third) { Write-Host "  (none)" }

    Step "Launchable apps (these show up in a normal launcher)"
    $q = Adb shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER
    $launch = $q -split "`n" | Where-Object { $_ -match '^\s*\S+/\S+\s*$' } | ForEach-Object { $_.Trim() } | Sort-Object -Unique
    $launch | ForEach-Object { Write-Host "  $_" }
    if (-not $launch) { Write-Host "  (could not list; raw output follows)"; Write-Host $q }

    Write-Host ""
    Write-Host "The kiosk hides everything that is not on its allow-list (Spotify, Settings, MustacheOS and required system pieces)."
    Write-Host "Hiding is reversible. Look for vendor apps you would want to keep; if none, carry on with .\tools\provision.ps1"
    exit 0
}

# Owner lines from dumpsys (works on every Android version; `dpm list-owners` is Android 10+).
# Returns e.g. "Device Owner: ComponentInfo{com.foo/.Admin}" lines, or nothing when unowned.
function Get-Owners {
    $d = Adb shell dumpsys device_policy
    # Case-sensitive: '-match' would also catch 'testOnlyAdmin=' lines of ordinary device admins.
    $lines = $d -split "`n" | Where-Object { $_ -cmatch '^\s*(Device Owner|Profile Owner|admin=ComponentInfo)' }
    return (@($lines) -join "`n")
}

# ---- Current owner ----------------------------------------------------------
Step "Device owner state"
$owners = Get-Owners
if ($owners) { Write-Host $owners } else { Write-Host "  (no device or profile owner)" }
$isOurs  = $owners -match [regex]::Escape($pkg)
$foreign = (-not $isOurs) -and ($owners -match 'ComponentInfo|admin=|Device Owner|Profile Owner')

# ---- Unprovision ------------------------------------------------------------
if ($Unprovision) {
    Step "Un-provisioning"
    if (-not $isOurs) { Ok "MustacheOS is not device owner here; nothing to remove."; exit 0 }
    $r = Adb shell dpm remove-active-admin $admin
    Write-Host $r
    $after = Get-Owners
    if ($after -notmatch [regex]::Escape($pkg)) {
        Ok "Device owner removed. You can uninstall the app normally now."
        exit 0
    }
    Warn "adb cannot remove a non-test device owner (this is by design in Android)."
    Write-Host "Use the in-app route: open Maintenance (hot corner or long-press the status line, enter your PIN) > Remove device owner."
    Write-Host "If you cannot reach Maintenance (forgotten PIN): with USB debugging on, 'adb shell pm clear $pkg' resets the PIN (device owner survives);"
    Write-Host "otherwise factory reset via recovery mode. See INSTALL.md section 11."
    exit 1
}

# ---- Pre-flight -------------------------------------------------------------
Step "Pre-flight"
if (-not (Test-Path $Apk)) {
    Die "APK not found at $Apk`nBuild first:  .\tools\build.ps1   (or Android Studio > Build > Make Project)"
}
$Apk = (Resolve-Path $Apk).Path
Ok "APK: $Apk"

if ($foreign) {
    Die ("A DIFFERENT device owner / profile owner is already set on this device:`n$owners`n" +
         "Only one can exist. Remove it from its own app, or factory reset the device and skip account sign-in during setup.")
}

if ($isOurs) {
    Ok "MustacheOS is already device owner (skipping user/account checks)."
} else {
    $users = @(((Adb shell pm list users) -split "`n") | Where-Object { $_ -match 'UserInfo\{' })
    if ($users.Count -ne 1) {
        Die ("Found $($users.Count) users; device owner can only be set when there is exactly one.`n" +
             "Remove extra users / guest / work profiles: Settings > System > Multiple users (or Users), delete the others. Then re-run.`n" +
             "If you cannot, factory reset and provision before creating anything else.")
    }
    Ok "Exactly one user."

    $acctCount = @(((Adb shell dumpsys account) -split "`n") | Where-Object { $_ -match 'Account \{' }).Count
    if ($acctCount -ne 0) {
        Die ("Found $acctCount account(s) on the device; device owner can only be set with ZERO accounts.`n" +
             "On the device: Settings > Passwords & accounts (or Accounts) > tap each account > Remove account. That includes Google AND any vendor/manufacturer account.`n" +
             "Then re-run this script. If an account refuses to go away, factory reset and go through setup without signing in to anything.")
    }
    Ok "Zero accounts."
}

# ---- Install ----------------------------------------------------------------
Step "Installing APK"
$out = Adb install -r -t $Apk
if ($script:Rc -ne 0 -or $out -notmatch 'Success') {
    Explain-InstallFailure $out
    Die "adb install failed (exit code $script:Rc)."
}
Ok "Installed."

# ---- Device owner -----------------------------------------------------------
Step "Setting device owner"
if ($isOurs) {
    Ok "Already device owner."
} else {
    $out = Adb shell dpm set-device-owner $admin
    if ($out -notmatch 'Success') {
        Write-Host $out
        if ($out -match 'already (several|some) (users|accounts)|accounts|users') {
            Warn "Android still sees extra users or accounts. Re-check Settings > Accounts and Settings > Users, or factory reset."
        }
        Die "dpm set-device-owner did not report Success."
    }
    Ok "Device owner set."
}

# ---- HOME + launch ----------------------------------------------------------
Step "Making MustacheOS the HOME app and launching it"
Adb shell cmd package set-home-activity "$pkg/.KioskActivity" | Out-Null
Adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME | Out-Null

# ---- Keep Spotify alive with the screen off (failures are fine) -------------
Step "Exempting Spotify from battery restrictions"
Adb shell dumpsys deviceidle whitelist "+$spotify" | Out-Null
Adb shell cmd appops set $spotify RUN_ANY_IN_BACKGROUND allow | Out-Null
Ok "Requested (non-fatal if Spotify is not installed yet)."

# ---- Tuning (adb-only: DPM cannot set these) ---------------------------------
Step "Tuning for a low-end board"
foreach ($k in "window_animation_scale","transition_animation_scale","animator_duration_scale") {
    Adb shell settings put global $k 0 | Out-Null
}
Ok "System animations off."
# Push the ROM's software nav bar off the bottom edge (48dp at density 240 = 72px).
# Lock task already disables Home/Recents; this just stops the bar popping up on swipes.
$dens = ((Adb shell wm density) -replace '[^0-9]', '')
if ($dens -match '^\d+$') { $px = [int][math]::Round(48 * [int]$dens / 160) } else { $px = 72 }
Adb shell wm overscan "0,0,0,-$px" | Out-Null
Ok "Nav bar pushed off-screen (overscan -$px px). Undo: adb shell wm overscan reset"

# ---- Verify -----------------------------------------------------------------
Step "Verifying"
$final = Get-Owners
Write-Host $final
if ($final -notmatch [regex]::Escape($pkg)) { Die "Verification failed: $pkg is not listed as device owner." }
Ok "MustacheOS is device owner."

Write-Host ""
Write-Host "Next steps (see INSTALL.md section 5):" -ForegroundColor Cyan
Write-Host "  1. On the device, set your 6-digit Maintenance PIN (tap the top-right corner 5x fast, or long-press the status line)."
Write-Host "  2. Turn on Setup mode, add the Google account in Settings, update Spotify in Play Store, sign in to Spotify."
Write-Host "  3. Turn Setup mode off and run the lockdown checks (INSTALL.md section 6)."
