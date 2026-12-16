# Shared adb helpers for MustacheOS scripts. Dot-source it:  . "$PSScriptRoot\device.ps1"
# (ASCII only on purpose: Windows PowerShell 5.1 reads BOM-less files as ANSI.)
. "$PSScriptRoot\sdk.ps1"

$script:A  = @()    # adb device selector, e.g. @("-s","ABC123"); set by Select-Device
$script:Rc = 0      # exit code of the last Adb call

function Die($m)  { Write-Host ""; Write-Host "ERROR: $m" -ForegroundColor Red; exit 1 }
function Ok($m)   { Write-Host "  [ok] $m" -ForegroundColor Green }
function Warn($m) { Write-Host "  [!!] $m" -ForegroundColor Yellow }
function Step($m) { Write-Host ""; Write-Host "== $m" -ForegroundColor Cyan }

# Runs adb against the selected device, returns all output (stdout+stderr) as one string.
# The exit code is left in $script:Rc.
function Adb {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"   # native stderr must not become a terminating error
    try {
        $out = & $script:Adb @script:A @args 2>&1 | ForEach-Object { "$_" }
        $script:Rc = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    return (@($out) -join "`n")
}

# Starts the adb server, picks exactly one device, sets $script:A, returns the serial.
function Select-Device([string]$Serial, [switch]$AllowEmulator) {
    if (-not (Test-Path $script:Adb)) {
        Die "adb.exe not found at $script:Adb. Install 'Android SDK Platform-Tools' (Android Studio > SDK Manager > SDK Tools)."
    }
    $script:A = @()
    # Never pipe start-server: the forked daemon inherits the pipe and PowerShell hangs on it.
    # Nor use -Wait: it waits for the whole process tree, i.e. the forked daemon, forever.
    # Process.WaitForExit() waits for adb.exe itself only.
    $p = Start-Process -FilePath $script:Adb -ArgumentList "start-server" -NoNewWindow -PassThru
    if (-not $p.WaitForExit(30000)) { Warn "adb start-server still running after 30 s; continuing" }

    $all = @()
    foreach ($line in ((Adb devices) -split "`n")) {
        if ($line -match '^(\S+)\s+(device|unauthorized|offline|recovery|sideload|bootloader|authorizing|connecting|no permissions.*)\s*$') {
            $all += [pscustomobject]@{ Serial = $Matches[1]; State = $Matches[2] }
        }
    }
    $emus = @($all | Where-Object { $_.Serial -match '^emulator-' })

    if ($Serial) {
        $devs = @($all | Where-Object { $_.Serial -eq $Serial })
        if ($devs.Count -eq 0) {
            Die "Serial '$Serial' is not connected. adb sees: $((@($all | ForEach-Object { $_.Serial }) -join ', ')). Run '$script:Adb devices' to check."
        }
    } elseif ($AllowEmulator) {
        $devs = $all
    } else {
        $devs = @($all | Where-Object { $_.Serial -notmatch '^emulator-' })
    }

    if ($devs.Count -eq 0) {
        $extra = ""
        if ($emus.Count -gt 0 -and -not $AllowEmulator) { $extra = "`nAn emulator is running; add -Emulator if you meant to target it." }
        Die ("No Android device found by adb.`n" +
             "  1. Use a DATA cable (many cables are charge-only) and try another USB port, preferably directly on the PC.`n" +
             "  2. On the device: Settings > Developer options > USB debugging must be ON (Settings > About > tap Build number 7 times to reveal Developer options).`n" +
             "  3. Open Device Manager: if the G7 shows up under 'Other devices' or with a yellow '!' (MediaTek / Android ADB Interface), install the Google USB driver or the MediaTek USB VCOM/ADB driver.`n" +
             "  4. Set the phone USB mode to File transfer (MTP) rather than Charging only, then replug." + $extra)
    }
    if ($devs.Count -gt 1) {
        $list = ($devs | ForEach-Object { "  $($_.Serial)  ($($_.State))" }) -join "`n"
        Die "More than one device is connected:`n$list`nRe-run with -Serial <serial> (or unplug the others)."
    }

    $d = $devs[0]
    switch -Regex ($d.State) {
        '^unauthorized$' { Die "Device $($d.Serial) is unauthorized. Unlock it and accept the 'Allow USB debugging?' RSA prompt (tick 'Always allow'). No prompt? Developer options > Revoke USB debugging authorizations, unplug, replug, and try again." }
        '^offline$'      { Die "Device $($d.Serial) is offline. Unplug and replug the cable, then run '$script:Adb kill-server' and re-run this script. Try another USB port or cable if it persists." }
        '^device$'       { }
        default          { Die "Device $($d.Serial) is in state '$($d.State)', not 'device'. Boot it into normal Android mode and make sure USB debugging is on." }
    }
    $script:A = @("-s", $d.Serial)
    return $d.Serial
}

# Prints plain-English advice for a failed `adb install` output.
function Explain-InstallFailure([string]$Out) {
    Write-Host ""
    Write-Host "adb said:" -ForegroundColor Yellow
    Write-Host $Out
    Write-Host ""
    if ($Out -match 'UPDATE_INCOMPATIBLE|signatures do not match|INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES') {
        Warn "Signature mismatch: the installed app was signed with a different key than this APK."
        Warn "Fix: the old copy must go. On the emulator run .\tools\run-all.ps1 -WipeEmulator. On the G7 you cannot uninstall a device-owner app, so you need a factory reset (see INSTALL.md section 11)."
        Warn "Always build with the keystore at keystore\mustacheos.jks so future updates match."
    } elseif ($Out -match 'USER_RESTRICTED') {
        Warn "The device is refusing installs over USB."
        Warn "On the G7: Developer options > turn on 'Install via USB' / 'USB debugging (Security settings)' if present, and accept any prompt on the screen."
        Warn "If MustacheOS is already provisioned: Maintenance > Allow USB debugging first (the kiosk blocks app installs by default), then retry."
    } elseif ($Out -match 'VERSION_DOWNGRADE') {
        Warn "The installed MustacheOS has a HIGHER versionCode than this APK, and Android will not downgrade."
        Warn "Fix: build and install with .\tools\update.ps1 (it stamps a time-based versionCode that always goes up). Do not use a plain .\tools\build.ps1 APK to update."
    } elseif ($Out -match 'INSUFFICIENT_STORAGE') {
        Warn "Not enough free storage on the device."
    } elseif ($Out -match 'device offline|unauthorized|no devices') {
        Warn "The connection dropped. Replug the cable, accept the RSA prompt, and retry."
    } else {
        Warn "Unrecognised install failure; see the adb output above."
    }
}
