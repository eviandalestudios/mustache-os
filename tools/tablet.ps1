# Reach a Mustache OS player from this PC, over Wi-Fi or USB, to troubleshoot it.
#
#   .\tools\tablet.ps1                   # connect (Wi-Fi if possible) and show its state
#   .\tools\tablet.ps1 wifi              # turn on wireless debugging through the cable, then connect
#   .\tools\tablet.ps1 connect 192.168.1.20:42821      # when it isn't found by itself; remembered
#   .\tools\tablet.ps1 pair 192.168.1.20:37123 123456   # only for a PC the player doesn't know yet
#   .\tools\tablet.ps1 logs [-Follow]    # Mustache OS and crash log lines
#   .\tools\tablet.ps1 shot              # screenshot
#   .\tools\tablet.ps1 report            # state + logs + screenshot in one folder
#   .\tools\tablet.ps1 install [-Apk x]  # install over the existing app (default out\MustacheOS.apk)
#   .\tools\tablet.ps1 off               # turn wireless debugging off
#   [-Serial <adb serial>]               # when several players are connected
#
# Files go to out\tablet\ (git-ignored). Nothing here touches the PIN or the lock: a PC the
# player doesn't know must be allowed on its screen, which only works from Maintenance.
# (ASCII only on purpose: Windows PowerShell 5.1 reads BOM-less files as ANSI.)
param(
    [Parameter(Position = 0)]
    [ValidateSet("status","connect","wifi","pair","logs","shot","report","install","off")]
    [string]$Command = "status",
    [Parameter(Position = 1)][string]$Address = "",
    [Parameter(Position = 2)][string]$Code = "",
    [string]$Serial = "",
    [string]$Apk = "",
    [switch]$Follow
)
$ErrorActionPreference = "Stop"
# Not as the default above: Windows PowerShell started with -File has no $PSScriptRoot there yet.
if (-not $Apk) { $Apk = "$PSScriptRoot\..\out\MustacheOS.apk" }
. "$PSScriptRoot\device.ps1"

$pkg    = "com.uskali.spotkiosk"
$outDir = "$PSScriptRoot\..\out\tablet"
$saved  = "$outDir\address.txt"    # last address given to "connect"
$stamp  = Get-Date -Format "yyyyMMdd-HHmmss"

function Start-AdbServer {
    if (-not (Test-Path $script:Adb)) { Die "adb.exe not found at $script:Adb. Install 'Android SDK Platform-Tools' in Android Studio's SDK Manager." }
    # Not piped and not -Wait: both hang on the forked daemon (see device.ps1).
    $p = Start-Process -FilePath $script:Adb -ArgumentList "start-server" -NoNewWindow -PassThru
    if (-not $p.WaitForExit(30000)) { Warn "adb start-server still running after 30 s; continuing" }
}

# adb's device list. Wi-Fi serials can contain spaces ("adb-XYZ (2)._adb-tls-connect._tcp"), so split on the tab.
function Get-Connections {
    $script:A = @()
    foreach ($line in ((Adb devices) -split "`n")) {
        if ($line -match "^(.+?)\t(\S.*?)\s*$") {
            $s = $Matches[1]; $state = $Matches[2]
            if ($s -match '^emulator-') { continue }
            [pscustomobject]@{ Serial = $s; State = $state; Wifi = ($s -match '_adb-tls-connect|:\d+$') }
        }
    }
}

# Asks adb which players announce wireless debugging on this network, and connects to them.
# Only a player that already trusts this PC lets it in.
function Connect-Wifi([switch]$UseSaved) {
    $script:A = @()
    $announced = $false
    foreach ($line in ((Adb mdns services) -split "`n")) {
        if ($line -match '^adb-\S.*_adb-tls-connect\._tcp\S*\s+(\S+:\d+)\s*$') { $announced = $true; Adb connect $Matches[1] | Out-Null }
    }
    # Some networks or players never announce it (seen on the Tab A7 Lite), so fall back on the last known address.
    if ($UseSaved -and -not $announced -and (Test-Path $saved)) { Adb connect (Get-Content $saved -Raw).Trim() | Out-Null }
}

# Ready connections that run Mustache OS, cable first: it can't drop when Wi-Fi sleeps.
function Get-Players {
    $found = @()
    foreach ($c in @(Get-Connections | Where-Object { $_.State -eq "device" } | Sort-Object Wifi)) {
        if ($Serial -and $c.Serial -ne $Serial) { continue }
        $script:A = @("-s", $c.Serial)
        if ((Adb shell pm path $pkg) -notmatch 'package:') { continue }
        $hw = (Adb shell getprop ro.serialno).Trim()
        $found += [pscustomobject]@{ Serial = $c.Serial; Wifi = $c.Wifi; Hardware = $hw }
    }
    return ,$found
}

function Select-Player([switch]$Usb, [switch]$Wifi) {
    Start-AdbServer
    $players = @()
    # adb needs a few seconds after starting to hear the player on the network.
    for ($i = 0; $i -lt 5; $i++) {
        # An address that no longer answers is slow to fail: try it once, and only when nothing is connected yet.
        if (-not $Usb -and $i -gt 0) { Connect-Wifi -UseSaved:($i -eq 1) }
        $players = @((Get-Players) | Where-Object { (-not $Usb -or -not $_.Wifi) -and (-not $Wifi -or $_.Wifi) })
        if ($players.Count -gt 0) { break }
        Start-Sleep -Seconds 2
    }
    if ($players.Count -eq 0) {
        $waiting = @(Get-Connections | Where-Object { $_.State -ne "device" } | ForEach-Object { "$($_.Serial) is $($_.State)" }) -join "; "
        if ($waiting) { $waiting = "`nadb sees: $waiting" }
        if ($Usb) {
            Die ("No player found on the cable.$waiting`n" +
                 "On the player: Maintenance > Allow PC connection, plug in the cable, tick 'Always allow' and tap Allow.")
        }
        Die ("No player found on Wi-Fi or USB.$waiting`n" +
             "  - Turn the player's screen on and check that it's on your home Wi-Fi, not a guest network. The PC can be wired.`n" +
             "  - Wireless debugging switches itself off when the player leaves Wi-Fi. To turn it back on:`n" +
             "    Maintenance > Android settings > Developer options > Wireless debugging,`n" +
             "    or plug in the cable and run .\tools\tablet.ps1 wifi`n" +
             "  - If it's on, use the 'IP address & Port' from that same screen:`n" +
             "    .\tools\tablet.ps1 connect <address:port>   (the port changes each time it's turned on)")
    }
    $hardware = @($players | ForEach-Object { $_.Hardware } | Select-Object -Unique)
    if ($hardware.Count -gt 1) {
        Die ("More than one player is connected. Re-run with -Serial and one of:`n" +
             (($players | ForEach-Object { "  $($_.Serial)" }) -join "`n"))
    }
    $script:A = @("-s", $players[0].Serial)
    return $players[0]
}

function Get-Setting([string]$Name) { return (Adb shell settings get global $Name).Trim() }

function Get-State {
    $version  = Adb shell dumpsys package $pkg
    $name     = if ($version -match 'versionName=(\S+)') { $Matches[1] } else { "?" }
    $codeNow  = if ($version -match 'versionCode=(\d+)') { $Matches[1] } else { "?" }
    $lock     = if ((Adb shell dumpsys activity activities) -match 'mLockTaskModeState=(\w+)') { $Matches[1] } else { "?" }
    $owner    = (Adb shell dumpsys device_policy) -cmatch "Device Owner:[\s\S]{0,200}$([regex]::Escape($pkg))"
    $battery  = if ((Adb shell dumpsys battery) -match '(?m)^\s*level: (\d+)') { "$($Matches[1])%" } else { "?" }
    return @(
        "Model:              $((Adb shell getprop ro.product.model).Trim()), Android $((Adb shell getprop ro.build.version.release).Trim())"
        "Mustache OS:        $name (code $codeNow)"
        "Device owner:       $(if ($owner) { 'yes' } else { 'NO' })"
        "Lock:               $lock"
        "USB debugging:      $(Get-Setting 'adb_enabled')"
        "Wireless debugging: $(Get-Setting 'adb_wifi_enabled')"
        "Battery:            $battery"
        "Clock:              $((Adb shell date).Trim())"
        "Up since:           $((Adb shell uptime -s).Trim())"
    )
}

$logFilter = @("SpotKiosk:V", "LockTaskController:V", "ActivityTaskManager:W", "AndroidRuntime:E", "*:S")
# Cut to size here: logcat's own -t counts lines before filtering, which can leave nothing.
function Get-Logs {
    $lines = @((Adb logcat -d -v threadtime @logFilter) -split "`n")
    return (($lines | Select-Object -Last 2000) -join "`n")
}

function New-OutDir([string]$Path) {
    New-Item -ItemType Directory -Force $Path | Out-Null
    return (Resolve-Path $Path).Path
}

# Through a file on the player: PowerShell 5.1 mangles binary output in a pipe.
function Save-Shot([string]$File) {
    $tmp = "/data/local/tmp/mustache-shot.png"
    $out = Adb shell screencap -p $tmp
    if ($script:Rc -eq 0) { $out = Adb pull $tmp $File }
    $failed = $script:Rc -ne 0
    Adb shell rm -f $tmp | Out-Null
    if ($failed) { Die "Could not take a screenshot: $out" }
}

function Show-Connection($p) { Ok "Connected to $($p.Hardware) over $(if ($p.Wifi) { 'Wi-Fi' } else { 'USB' })" }

switch ($Command) {
    "status" {
        Show-Connection (Select-Player)
        Get-State | ForEach-Object { Write-Host "  $_" }
    }
    "connect" {
        if ($Address -notmatch '^[\w.-]+:\d+$') {
            Die ("Read the 'IP address & Port' on the player: Maintenance > Android settings > Developer options > Wireless debugging.`n" +
                 "Then: .\tools\tablet.ps1 connect <address:port>")
        }
        Start-AdbServer
        $out = Adb connect $Address
        if ($out -notmatch '(?m)^(already )?connected to') { Die "Could not connect to ${Address}: $out`nCheck the port on the player: it changes each time wireless debugging restarts. If this PC isn't in the player's list of paired devices yet, use .\tools\tablet.ps1 pair first." }
        $Serial = $Address
        Show-Connection (Select-Player)
        New-OutDir $outDir | Out-Null
        Set-Content $saved $Address -Encoding ascii
        Get-State | ForEach-Object { Write-Host "  $_" }
    }
    "wifi" {
        Show-Connection (Select-Player -Usb)
        $api = [int](Adb shell getprop ro.build.version.sdk).Trim()
        if ($api -lt 30) { Die "Wireless debugging needs Android 11 or newer. Use the cable with this player." }
        Adb shell settings put global adb_wifi_enabled 1 | Out-Null
        Start-Sleep -Seconds 3    # Android switches it back off when this network isn't allowed yet
        if ((Get-Setting "adb_wifi_enabled") -ne "1") {
            Die ("Android wants a yes for this Wi-Fi network first, once. On the player:`n" +
                 "  1. Maintenance > Android settings > Developer options > Wireless debugging: turn it on.`n" +
                 "  2. Tick 'Always allow on this network' and tap Allow.`n" +
                 "Then run this again.")
        }
        Ok "Wireless debugging is on"
        Show-Connection (Select-Player -Wifi)
        Write-Host "  You can unplug the cable."
    }
    "pair" {
        if ($Address -notmatch '^\S+:\d+$' -or $Code -notmatch '^\d{6}$') {
            Die ("On the player: Maintenance > Android settings > Developer options > Wireless debugging > Pair device with pairing code.`n" +
                 "Then: .\tools\tablet.ps1 pair <address:port> <6-digit code>")
        }
        Start-AdbServer
        $out = Adb pair $Address $Code
        if ($out -notmatch 'Successfully paired') { Die "Pairing failed: $out" }
        Ok "Paired"
        Show-Connection (Select-Player -Wifi)
    }
    "logs" {
        Show-Connection (Select-Player)
        if ($Follow) { & $script:Adb @script:A logcat -v threadtime @logFilter }
        else { Write-Host (Get-Logs) }
    }
    "shot" {
        Show-Connection (Select-Player)
        $file = Join-Path (New-OutDir $outDir) "shot-$stamp.png"
        Save-Shot $file
        Ok $file
    }
    "report" {
        Show-Connection (Select-Player)
        $dir = New-OutDir "$outDir\report-$stamp"
        Get-State | Out-File "$dir\state.txt" -Encoding utf8
        Get-Logs  | Out-File "$dir\log.txt" -Encoding utf8
        $crashes = Adb logcat -d -b crash -v threadtime
        if (-not $crashes.Trim()) { $crashes = "No crashes recorded." }
        $crashes | Out-File "$dir\crashes.txt" -Encoding utf8
        Save-Shot "$dir\screen.png"
        Get-Content "$dir\state.txt" | ForEach-Object { Write-Host "  $_" }
        Ok $dir
    }
    "install" {
        if (-not (Test-Path $Apk)) { Die "No APK at $Apk. Build one with .\tools\release.ps1." }
        Show-Connection (Select-Player)
        $out = Adb install -r (Resolve-Path $Apk).Path
        if ($script:Rc -ne 0 -or $out -notmatch 'Success') { Explain-InstallFailure $out; exit 1 }
        Ok "Installed"
        Get-State | ForEach-Object { Write-Host "  $_" }
    }
    "off" {
        $p = Select-Player
        Show-Connection $p
        # Over Wi-Fi this cuts the connection it travels on, so an error here is expected.
        Adb shell settings put global adb_wifi_enabled 0 | Out-Null
        if (-not $p.Wifi -and (Get-Setting "adb_wifi_enabled") -ne "0") { Die "Android left wireless debugging on." }
        Ok "Wireless debugging is off"
    }
}
