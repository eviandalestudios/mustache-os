# MustacheOS helper: sideload/upgrade the Yoto app (com.yotoplay.yoto) on the connected G7.
# Takes the newest yoto*.apk / *.xapk / *.apks / *.apkm in Downloads (or -Path <file>).
# XAPK/APKS/APKM are zips of split APKs: base + config splits. We install base, the
# arm64-v8a ABI split (dropping other ABIs) and every density/language split in one
# `adb install-multiple`. Yoto 3.33+ needs Android 10; the G7 (Android 9) needs 3.32.1 or older.
# (ASCII only on purpose: Windows PowerShell 5.1 reads BOM-less files as ANSI.)
param([string]$Path, [string]$Serial)
. "$PSScriptRoot\device.ps1"
$Pkg = "com.yotoplay.yoto"

if (-not $Path) {
    $dl = Join-Path $env:USERPROFILE "Downloads"
    $f = Get-ChildItem $dl -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -like "*yoto*" -and $_.Extension -in ".apk", ".xapk", ".apks", ".apkm" } |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $f) { Die "No yoto*.apk/.xapk/.apks/.apkm in $dl. Download Yoto 3.32.1 (or older) there first." }
    $Path = $f.FullName
}
if (-not (Test-Path $Path)) { Die "Not found: $Path" }
Write-Host "Using $Path"

$null = Select-Device -Serial $Serial
Step "Before"
$v = (Adb shell dumpsys package $Pkg) -split "`n" | Where-Object { $_ -match "versionName" } | Select-Object -First 1
if ($v) { Write-Host "  $($v.Trim())" } else { Write-Host "  (not installed)" }

$ext = [IO.Path]::GetExtension($Path).ToLower()
Step "Installing"
if ($ext -eq ".apk") {
    $out = Adb install -r $Path
} else {
    $tmp = Join-Path $env:TEMP ("yoto-split-" + [guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tmp | Out-Null
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    try { [IO.Compression.ZipFile]::ExtractToDirectory($Path, $tmp) }
    catch { Die "Could not unzip $Path ($($_.Exception.Message)). An encrypted .apkm needs APKMirror Installer; get the .xapk instead." }

    $man = Join-Path $tmp "manifest.json"
    if (Test-Path $man) {
        try {
            $m = Get-Content $man -Raw | ConvertFrom-Json
            Write-Host "  Package: $($m.package_name)  version: $($m.version_name)  minSdk: $($m.min_sdk_version)"
            if ($m.package_name -and $m.package_name -ne $Pkg) { Die "This file is $($m.package_name), not $Pkg." }
            if ($m.min_sdk_version -and [int]$m.min_sdk_version -gt 28) {
                Die "This build needs Android API $($m.min_sdk_version); the G7 is Android 9 (API 28). Get Yoto 3.32.1 or older."
            }
        } catch { Warn "manifest.json unreadable; continuing" }
    }
    if (Get-ChildItem $tmp -Recurse -Filter *.obb) { Warn "This XAPK has OBB data; Yoto shouldn't need it, skipping." }

    $apks = @(Get-ChildItem $tmp -Recurse -Filter *.apk)
    if ($apks.Count -eq 0) { Die "No .apk files inside $Path" }
    $abiRx = 'arm64_v8a|armeabi_v7a|armeabi|x86_64|x86|mips64|mips'
    $hasArm64 = @($apks | Where-Object { $_.Name -match 'arm64_v8a' }).Count -gt 0
    $pick = $apks | Where-Object {
        if ($_.Name -notmatch $abiRx) { $true }                 # base, density, language splits
        elseif ($hasArm64) { $_.Name -match 'arm64_v8a' }       # the G7 is arm64-v8a
        else { $_.Name -match 'armeabi_v7a' }
    }
    $pick | ForEach-Object { Write-Host "  + $($_.Name)" }
    $out = Adb install-multiple -r @($pick | ForEach-Object { $_.FullName })
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}
Write-Host $out
if ($out -notmatch "Success") {
    if ($out -match "USER_RESTRICTED") { Die "Install blocked. Turn Setup mode ON in Maintenance and rerun." }
    if ($out -match "OLDER_SDK|INSTALL_FAILED_OLDER_SDK") { Die "This Yoto version needs a newer Android than the G7 has. Get 3.32.1 or older." }
    if ($out -match "VERSION_DOWNGRADE") { Die "A newer Yoto is already installed. Uninstall it first: adb shell pm uninstall $Pkg" }
    Die "Install failed; see the message above."
}

Step "After"
$v = (Adb shell dumpsys package $Pkg) -split "`n" | Where-Object { $_ -match "versionName" } | Select-Object -First 1
if ($v) { Ok $v.Trim() }
$null = Adb shell monkey -p $Pkg -c android.intent.category.LAUNCHER 1
Ok "Yoto launched on the G7. Sign in there (Setup mode ON), then turn Setup mode OFF."
