# One-shot: SDK tools -> AVD -> emulator -> build -> provision.
# Idempotent; safe to re-run. Pauses at the end so the window stays readable.
#
#   -NoPause        do not wait for Enter at the end (used by watch.ps1)
#   -WipeEmulator   start the emulator with -wipe-data (needed once after the signing key changed;
#                   an emulator that is already running must be closed first)

param([switch]$NoPause, [switch]$WipeEmulator)
# Continue: native tools write warnings to stderr, fatal under Stop when output is redirected
# (e.g. from watch.ps1). We check $LASTEXITCODE explicitly instead.
$ErrorActionPreference = "Continue"
$root = Resolve-Path "$PSScriptRoot\.."
Set-Location $root
Start-Transcript -Path "$root\tools\run-all.log" -Append | Out-Null

function Step($m) { Write-Host "`n== $m" -ForegroundColor Cyan }

try {
    # ---- Java: use Android Studio's bundled JDK ---------------------------------
    $jbr = @("$env:ProgramFiles\Android\Android Studio\jbr",
             "$env:LOCALAPPDATA\Programs\Android Studio\jbr") | Where-Object { Test-Path "$_\bin\java.exe" } | Select-Object -First 1
    if (-not $jbr) { throw "Android Studio JBR not found" }
    $env:JAVA_HOME = $jbr
    $env:Path = "$jbr\bin;$env:Path"
    Write-Host "JDK: $jbr"

    # ---- SDK ---------------------------------------------------------------------
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
    $env:ANDROID_HOME = $sdk; $env:ANDROID_SDK_ROOT = $sdk
    Write-Host "SDK: $sdk"

    $sdkmgr = Get-ChildItem "$sdk\cmdline-tools\*\bin\sdkmanager.bat" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    if (-not $sdkmgr) {
        Step "Installing Android SDK command-line tools"
        $zip = "$env:TEMP\cmdline-tools.zip"
        Invoke-WebRequest "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip" -OutFile $zip
        $tmp = "$env:TEMP\cmdline-tools-extract"
        if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
        Expand-Archive $zip -DestinationPath $tmp
        New-Item -ItemType Directory -Force "$sdk\cmdline-tools" | Out-Null
        Move-Item "$tmp\cmdline-tools" "$sdk\cmdline-tools\latest" -Force
        $sdkmgr = "$sdk\cmdline-tools\latest\bin\sdkmanager.bat"
    }
    $avdmgr = Join-Path (Split-Path $sdkmgr) "avdmanager.bat"

    Step "Accepting licenses + installing emulator, platform-tools, API 33 Play image"
    $adb = "$sdk\platform-tools\adb.exe"
    $emu = "$sdk\emulator\emulator.exe"
    $image = "system-images;android-33;google_apis_playstore;x86_64"

    $yes = ("y`n" * 30)
    $yes | cmd /c "`"$sdkmgr`" --licenses 2>&1" | Out-Null

    # Only install what is missing. NOTE: cmd.exe splits unquoted ';' so every
    # package name must be passed with embedded quotes.
    $want = @()
    if (-not (Test-Path $adb)) { $want += "platform-tools" }
    if (-not (Test-Path $emu)) { $want += "emulator" }
    if (-not (Test-Path "$sdk\system-images\android-33\google_apis_playstore\x86_64\system.img")) { $want += $image }

    # Only stop adb when platform-tools itself is about to be (re)installed;
    # otherwise leave Android Studio's / the phone's adb server alone.
    if ($want -contains "platform-tools") {
        if (Test-Path $adb) { & $adb kill-server 2>$null | Out-Null }
        Get-Process adb -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    }

    if ($want.Count) {
        $quoted = ($want | ForEach-Object { "`"$_`"" }) -join " "
        cmd /c "`"$sdkmgr`" $quoted"
        if ($LASTEXITCODE -ne 0) { throw "sdkmanager failed installing: $quoted" }
    } else { Write-Host "All SDK packages already present" }

    # ---- AVD ---------------------------------------------------------------------
    $avdIni = "$env:USERPROFILE\.android\avd\G7.avd\config.ini"
    if (-not (Test-Path $avdIni)) {
        Step "Creating AVD 'G7' (480x800, 3 GB RAM)"
        "no" | cmd /c "`"$avdmgr`" create avd -n G7 -k `"$image`" -d pixel --force"
    } else { Write-Host "AVD 'G7' already exists" }
    # Always (re)apply our hardware profile; small data partition so it fits on a tight C: drive.
    $cfg = Get-Content $avdIni | Where-Object { $_ -notmatch '^(hw\.lcd\.(width|height|density)|hw\.ramSize|hw\.keyboard|hw\.mainKeys|disk\.dataPartition\.size)=' }
    $cfg += @("hw.lcd.width=480","hw.lcd.height=800","hw.lcd.density=240","hw.ramSize=3072","hw.keyboard=yes","hw.mainKeys=no","disk.dataPartition.size=4G")
    Set-Content $avdIni $cfg -Encoding utf8
    $free = [math]::Round((Get-PSDrive C).Free / 1GB, 1)
    Write-Host "Free space on C: ${free} GB"

    # ---- Build (in parallel with emulator boot) ----------------------------------
    Step "Starting emulator"
    $emuLog = "$root\tools\emulator.log"
    # A one-shot wipe marker lets the watcher (which only knows "build") request a wipe.
    $wipeMarker = "$root\tools\.wipe-once"
    if (Test-Path $wipeMarker) { $WipeEmulator = $true; Remove-Item $wipeMarker -Force; Write-Host "Wipe requested via .wipe-once" -ForegroundColor Yellow }

    # Is an emulator actually responsive? "device" state within 20 s, otherwise treat it as hung.
    $healthy = $false
    foreach ($i in 1..4) {
        $devs = (& $adb devices 2>&1) -join "`n"
        if ($devs -match 'emulator-\d+\s+device\b') { $healthy = $true; break }
        if ($devs -notmatch 'emulator-\d+') { break }   # nothing listed at all
        Start-Sleep 5
    }
    $qemu = Get-Process qemu-system-x86_64 -ErrorAction SilentlyContinue
    if ($qemu -and (-not $healthy -or $WipeEmulator)) {
        Write-Host ("Stopping " + ($(if ($healthy) { "running" } else { "hung/offline" })) + " emulator process(es) " + ($qemu.Id -join ",")) -ForegroundColor Yellow
        $qemu | Stop-Process -Force -ErrorAction SilentlyContinue
        Get-Process emulator -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
        & $adb kill-server 2>&1 | Out-Null
        Start-Sleep 3
        $healthy = $false
    }
    if (-not $healthy) {
        Write-Host "accel-check:"; & $emu -accel-check 2>&1 | ForEach-Object { "  $_" }
        $emuArgs = "-avd G7 -no-snapshot-load -no-boot-anim -verbose"
        if ($WipeEmulator) { $emuArgs += " -wipe-data"; Write-Host "Wiping emulator user data (-wipe-data)" -ForegroundColor Yellow }
        Start-Process $emu -ArgumentList $emuArgs `
            -RedirectStandardOutput $emuLog -RedirectStandardError "$root\tools\emulator.err.log"
    } else {
        Write-Host "An emulator is already running and responsive"
    }

    # Version code: minutes since 2026-01-01 00:00Z, so every build is newer than the last.
    $epoch = New-Object DateTime 2026, 1, 1, 0, 0, 0, ([DateTimeKind]::Utc)
    $vc = [int][math]::Floor(((Get-Date).ToUniversalTime() - $epoch).TotalMinutes)

    Step "Building APK (versionCode $vc)"
    & .\gradlew.bat :app:assembleDebug "-PversionCode=$vc"
    if ($LASTEXITCODE -ne 0) { throw "gradle build failed" }
    $apk = "$root\app\build\outputs\apk\debug\app-debug.apk"

    Step "Waiting for emulator to boot"
    $deadline = (Get-Date).AddMinutes(6)
    $booted = ""
    $serial = $null
    do {
        Start-Sleep 5
        $m = [regex]::Match(((& $adb devices 2>&1) -join "`n"), 'emulator-\d+(?=\s+device\b)')
        if ($m.Success) {
            $serial = $m.Value
            $prev = $ErrorActionPreference; $ErrorActionPreference = "Continue"
            try { $booted = "$(& $adb -s $serial shell getprop sys.boot_completed 2>&1)".Trim() } catch { $booted = "" }
            $ErrorActionPreference = $prev
            if ($booted -ne "1") { $booted = "" }
        }
        Write-Host -NoNewline "."
        if (-not (Get-Process qemu-system-x86_64 -ErrorAction SilentlyContinue)) {
            Write-Host "Emulator process is not running. Last emulator output:" -ForegroundColor Yellow
            if (Test-Path $emuLog) { Get-Content $emuLog -Tail 40 }
            if (Test-Path "$root\tools\emulator.err.log") { Get-Content "$root\tools\emulator.err.log" -Tail 40 }
            throw "emulator exited"
        }
    } while ($booted -ne "1" -and (Get-Date) -lt $deadline)
    if ($booted -ne "1") {
        if (Test-Path $emuLog) { Get-Content $emuLog -Tail 40 }
        throw "emulator did not finish booting in 6 min"
    }
    Write-Host "`nEmulator serial: $serial"
    Start-Sleep 5

    # ---- Provision ---------------------------------------------------------------
    $pkg = "com.uskali.spotkiosk"
    Step "Installing MustacheOS"
    $out = (& $adb -s $serial install -r -t $apk 2>&1 | ForEach-Object { "$_" }) -join "`n"
    Write-Host $out
    if ($LASTEXITCODE -ne 0 -or $out -notmatch "Success") {
        if ($out -match "UPDATE_INCOMPATIBLE|INCONSISTENT_CERTIFICATES") {
            throw "adb install failed: signature mismatch. The AVD holds an app signed with an older key. Re-run with -WipeEmulator (close the emulator first)."
        }
        throw "adb install failed"
    }

    Step "Setting device owner"
    $owners = (& $adb -s $serial shell dpm list-owners 2>&1) -join "`n"
    if ($owners -match [regex]::Escape($pkg)) {
        Write-Host "Already device owner"
    } else {
        $dpm = (& $adb -s $serial shell dpm set-device-owner "$pkg/.AdminReceiver" 2>&1 | ForEach-Object { "$_" }) -join "`n"
        Write-Host $dpm
        if ($dpm -notmatch "Success") {
            throw "dpm set-device-owner failed (an account or second user exists on the AVD? Re-run with -WipeEmulator)"
        }
    }

    Step "Making it HOME and launching"
    & $adb -s $serial shell cmd package set-home-activity "$pkg/.KioskActivity"
    & $adb -s $serial shell am start -a android.intent.action.MAIN -c android.intent.category.HOME | Out-Null

    Step "Result"
    & $adb -s $serial shell dpm list-owners
    Write-Host "`nDONE. On the emulator: set your PIN on first Maintenance entry (tap top-right corner 5x fast, or long-press the status line), turn on Setup mode, then add a Google account in Settings. Spotify cannot install on the x86 emulator: use Maintenance > Choose locked app > Musicolet to test." -ForegroundColor Green
    $global:LASTEXITCODE = 0
}
catch {
    Write-Host "`nFAILED: $_" -ForegroundColor Red
    Write-Host $_.ScriptStackTrace
    $global:LASTEXITCODE = 1
}
finally {
    Stop-Transcript | Out-Null
    Write-Host "`nLog: $root\tools\run-all.log"
    if (-not $NoPause) { Read-Host "Press Enter to close" }
}
