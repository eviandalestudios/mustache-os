# Builds a signed release APK for QR-code setup and prints the QR payload.
#
# Usage: .\tools\release.ps1 [-VersionCode N]
# The version people see (e.g. 0.2.0) comes from the VERSION file; bump it before a release.
#
# Needs your own signing key (see README "Signing key") with the passwords in
# %USERPROFILE%\.gradle\gradle.properties. Writes:
#   out\MustacheOS.apk          upload this to a GitHub release as "MustacheOS.apk"
#   out\MustacheOS-Installer.zip  one-click Windows installer, upload to the same release
#   out\provisioning.json       the QR code's content (no secrets in it)
# The QR names the APK by the release "latest" URL and pins it by the signing certificate,
# so the same QR keeps working for every future release signed with the same key.

param([int]$VersionCode = 0)
$ErrorActionPreference = "Stop"
$root = Resolve-Path "$PSScriptRoot\.."
$props = "$env:USERPROFILE\.gradle\gradle.properties"

function Get-Prop([string]$name) {
    if (-not (Test-Path $props)) { return $null }
    $line = Get-Content $props | Where-Object { $_ -match "^\s*$name\s*=" } | Select-Object -First 1
    if ($line) { return ($line -split '=', 2)[1].Trim() } else { return $null }
}

$keystore = Get-Prop "MOS_KEYSTORE"; if (-not $keystore) { $keystore = "keystore\mustacheos.jks" }
if (-not [IO.Path]::IsPathRooted($keystore)) { $keystore = Join-Path $root $keystore }
$storePw = Get-Prop "MOS_STORE_PASSWORD"
$alias = Get-Prop "MOS_KEY_ALIAS"; if (-not $alias) { $alias = "mustacheos" }
if (-not (Test-Path $keystore)) { throw "No keystore at $keystore. Make one first (README, 'Signing key')." }
if (-not $storePw) { throw "MOS_STORE_PASSWORD is not set in $props." }

if ($VersionCode -le 0) { $VersionCode = [int]([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() / 3600) }
& "$PSScriptRoot\build.ps1" "-PversionCode=$VersionCode" :app:assembleRelease
if ($LASTEXITCODE -ne 0) { throw "Build failed." }

$apk = Join-Path $root "app\build\outputs\apk\release\app-release.apk"
$out = Join-Path $root "out"
New-Item -ItemType Directory -Force $out | Out-Null
Copy-Item $apk "$out\MustacheOS.apk" -Force

# Signature checksum = SHA-256 of the signing certificate (DER), URL-safe base64, no padding.
$keytool = Join-Path $env:JAVA_HOME "bin\keytool.exe"
if (-not (Test-Path $keytool)) { $keytool = "keytool" }
$der = "$out\cert.der"
& $keytool -exportcert -keystore $keystore -storepass $storePw -alias $alias -file $der | Out-Null
$hash = [Security.Cryptography.SHA256]::Create().ComputeHash([IO.File]::ReadAllBytes($der))
Remove-Item $der
$checksum = [Convert]::ToBase64String($hash).TrimEnd('=').Replace('+', '-').Replace('/', '_')

$payload = [ordered]@{
    "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME"       = "com.uskali.spotkiosk/.AdminReceiver"
    "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION" = "https://github.com/eviandalestudios/mustache-os/releases/latest/download/MustacheOS.apk"
    "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM"   = $checksum
    "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED"     = $true
    "android.app.extra.PROVISIONING_SKIP_ENCRYPTION"                   = $true
}
$json = $payload | ConvertTo-Json -Compress

# One-click Windows installer (fallback for players whose setup screen can't scan a QR).
$stage = "$out\installer"
Remove-Item $stage -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$stage\tools" | Out-Null
Copy-Item "$root\installer\*" $stage
Copy-Item "$root\tools\provision.ps1", "$root\tools\device.ps1", "$root\tools\sdk.ps1" "$stage\tools"
Compress-Archive "$stage\*" "$out\MustacheOS-Installer.zip" -Force
Remove-Item $stage -Recurse -Force
[IO.File]::WriteAllText("$out\provisioning.json", $json)

Write-Host ""
$versionName = (Get-Content (Join-Path $root "VERSION") -ErrorAction SilentlyContinue | Select-Object -First 1)
Write-Host "Version:      $versionName (code $VersionCode)  -> tag the GitHub release v$versionName"
Write-Host "APK:          $out\MustacheOS.apk  (upload to a GitHub release as MustacheOS.apk)"
Write-Host "Installer:    $out\MustacheOS-Installer.zip  (upload to the same release)"
Write-Host "QR payload:   $out\provisioning.json"
Write-Host $json
