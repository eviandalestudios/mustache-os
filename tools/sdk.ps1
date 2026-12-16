# Shared: locate the Android SDK and its tools without relying on PATH.
$script:Sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME }
              elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT }
              else { "$env:LOCALAPPDATA\Android\Sdk" }

if (-not (Test-Path $script:Sdk)) { throw "Android SDK not found at $script:Sdk. Set ANDROID_HOME." }

$script:Adb      = "$script:Sdk\platform-tools\adb.exe"
$script:EmulatorExe = "$script:Sdk\emulator\emulator.exe"   # not $Emulator: provision.ps1 has a [switch] of that name
$script:SdkMgr   = Get-ChildItem "$script:Sdk\cmdline-tools\*\bin\sdkmanager.bat" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
$script:AvdMgr   = Get-ChildItem "$script:Sdk\cmdline-tools\*\bin\avdmanager.bat" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName

function Require-CmdlineTools {
    if (-not $script:SdkMgr) {
        Write-Host ""
        Write-Host "Android SDK Command-line Tools are not installed." -ForegroundColor Yellow
        Write-Host "In Android Studio: Settings > Languages & Frameworks > Android SDK > 'SDK Tools' tab"
        Write-Host "  [x] Android SDK Command-line Tools (latest)"
        Write-Host "  [x] Android Emulator"
        Write-Host "Apply, then re-run this script."
        exit 1
    }
}
