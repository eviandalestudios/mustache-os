# Dumps kiosk-relevant device state to tools/diag.log.
# Account names are never written: only a count.
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = "$sdk\platform-tools\adb.exe"
$log = "$PSScriptRoot\diag.log"
$ErrorActionPreference = "Continue"
function Sec($t, $cmd) { "`n== $t" | Out-File $log -Append -Encoding utf8; (& $adb shell $cmd 2>&1) | Out-File $log -Append -Encoding utf8 }

"diag $(Get-Date)" | Out-File $log -Encoding utf8
(& $adb devices 2>&1) | Out-File $log -Append -Encoding utf8
Sec "owner"            "dpm list-owners"
Sec "user restrictions" "dumpsys user | grep -A 30 -i 'Restrictions'"
Sec "spotify installed" "pm list packages | grep -i spotify"
Sec "play store state"  "dumpsys package com.android.vending | grep -iE 'hidden|enabled=|versionName'"
Sec "gms version"       "dumpsys package com.google.android.gms | grep versionName"

"`n== accounts (count only)" | Out-File $log -Append -Encoding utf8
$acct = @(@(& $adb shell "dumpsys account" 2>&1) | Where-Object { "$_" -match 'Account \{' }).Count
"account count: $acct" | Out-File $log -Append -Encoding utf8

Sec "abi"               "getprop ro.product.cpu.abilist"
Sec "kiosk prefs"       "run-as com.uskali.spotkiosk cat shared_prefs/kiosk.xml"
Sec "lock task"         "dumpsys activity activities | grep -A 12 'LockTaskController:'"
Sec "tasks"             "dumpsys activity activities | grep -E '^ *Task id|mLockTaskAuth|affinity=|realActivity='"
Sec "lock task pkgs"     "dumpsys device_policy | grep -iA3 -E 'lockTask|LockTask'"
Sec "logcat kiosk"       "logcat -d -s SpotKiosk:* LockTaskController:* AndroidRuntime:E | tail -60"
"done" | Out-File $log -Append -Encoding utf8
