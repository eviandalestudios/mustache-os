# Builds Mustache OS Parent Controls for Google Play, signed with the studio's upload key.
#
# Usage: double-click tools\play-build.cmd and type the upload key's password.
# The password is used for this build only: it isn't saved or shown.
# Writes out\ParentControls.aab. Uploads nothing; tools\play_upload.js does that.

param([string]$Keystore = "$env:USERPROFILE\EviandaleStudiosSigning\magicplace-upload.jks", [string]$Alias = "upload")
$ErrorActionPreference = "Stop"
$root = Resolve-Path "$PSScriptRoot\.."
$aab = Join-Path $root "parent\build\outputs\bundle\release\parent-release.aab"
if (-not (Test-Path $Keystore)) { throw "No upload key at $Keystore." }

$secure = Read-Host "Password of the studio's upload key" -AsSecureString
if ($secure.Length -eq 0) { throw "No password typed." }
$ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try {
    $env:PLAY_UPLOAD_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)
    $env:PLAY_UPLOAD_KEYSTORE = $Keystore
    $env:PLAY_UPLOAD_ALIAS = $Alias
    Remove-Item $aab -ErrorAction SilentlyContinue
    & "$PSScriptRoot\build.ps1" --no-daemon :parent:bundleRelease
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $aab)) { throw "Build failed. If it says the password was incorrect, run this again." }
} finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
    Remove-Item Env:PLAY_UPLOAD_PASSWORD, Env:PLAY_UPLOAD_KEYSTORE, Env:PLAY_UPLOAD_ALIAS -ErrorAction SilentlyContinue
}

New-Item -ItemType Directory -Force "$root\out" | Out-Null
Copy-Item $aab "$root\out\ParentControls.aab" -Force
Write-Host ""
Write-Host "Done: $root\out\ParentControls.aab" -ForegroundColor Green
