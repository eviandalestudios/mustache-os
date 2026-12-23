# Builds the APK using Android Studio's bundled JDK (JBR), regardless of
# whatever ancient Java happens to be on PATH / JAVA_HOME.
#
# Usage: .\tools\build.ps1 [gradle args...]      (default: assembleDebug)
# Every argument is forwarded to gradlew.bat verbatim, e.g.
#   .\tools\build.ps1 "-PversionCode=123" :app:assembleRelease
# Exits with gradle's exit code.

$ErrorActionPreference = "Stop"
$gradleArgs = @()
if ($args.Count -gt 0) { $gradleArgs = @($args | ForEach-Object { "$_" }) }
if ($gradleArgs.Count -eq 0) { $gradleArgs = @(":app:assembleDebug") }

$candidates = @(
    "$env:ProgramFiles\Android\Android Studio\jbr",
    "${env:ProgramFiles(x86)}\Android\Android Studio\jbr",
    "$env:LOCALAPPDATA\Programs\Android Studio\jbr",
    "$env:ProgramFiles\Android\Android Studio Preview\jbr"
)
$jbr = $candidates | Where-Object { Test-Path "$_\bin\java.exe" } | Select-Object -First 1
if (-not $jbr) {
    # Fall back to any JDK 17+ via the registry-less approach: look in common install roots.
    $jbr = Get-ChildItem "$env:ProgramFiles\Java", "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Microsoft" -Directory -ErrorAction SilentlyContinue |
        Where-Object { Test-Path "$($_.FullName)\bin\java.exe" } |
        Where-Object { (& "$($_.FullName)\bin\java.exe" -version 2>&1 | Select-String -Pattern 'version "(\d+)' ).Matches.Groups[1].Value -as [int] -ge 17 } |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $jbr) { throw "No JDK 17+ found. Install Android Studio (its bundled JBR is enough) or set JAVA_HOME to a JDK 17+." }

Write-Host "Using JDK: $jbr"
Write-Host "PowerShell: $($PSVersionTable.PSVersion)  Host: $($Host.Name)"
if ($env:GRADLE_OPTS) { Write-Host "GRADLE_OPTS=$env:GRADLE_OPTS" }
if ($env:JAVA_OPTS)   { Write-Host "JAVA_OPTS=$env:JAVA_OPTS" }
if ($env:JAVA_TOOL_OPTIONS) { Write-Host "JAVA_TOOL_OPTIONS=$env:JAVA_TOOL_OPTIONS" }
$env:JAVA_HOME = $jbr
$env:Path = "$jbr\bin;$env:Path"

# Quote each arg and hand the whole line to cmd.exe. This sidesteps PowerShell
# splatting / native-argument-passing differences between hosts and versions.
$argLine = ($gradleArgs | ForEach-Object { '"' + $_ + '"' }) -join ' '
$code = 0
Push-Location "$PSScriptRoot\.."
try {
    Write-Host "Running: .\gradlew.bat $argLine"
    & cmd.exe /d /c ".\gradlew.bat $argLine"
    $code = $LASTEXITCODE
} finally { Pop-Location }
exit $code
