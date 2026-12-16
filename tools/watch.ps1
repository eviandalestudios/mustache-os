# Watches tools\.trigger. Contents:
#   build -> run-all.ps1 (build + install + provision on the emulator)
#   diag  -> diag.ps1
#   wipe  -> run-all.ps1 -WipeEmulator (wipes the AVD data, then as "build")
# Anything else is ignored. Output goes to tools\watch.log.
# Start once with watch.cmd and leave the window open; Ctrl+C to stop.
$ErrorActionPreference = "Continue"
$trig = "$PSScriptRoot\.trigger"
$log  = "$PSScriptRoot\watch.log"
"watcher started $(Get-Date)" | Out-File $log -Encoding utf8
Write-Host "Watching $trig  (Ctrl+C to stop)"
while ($true) {
    if (Test-Path $trig) {
        $raw = $null
        try { $raw = Get-Content $trig -Raw -ErrorAction Stop } catch { $raw = $null }
        # Unreadable (still being written) or empty: leave the file alone and retry next tick.
        if (-not [string]::IsNullOrWhiteSpace($raw)) {
            $what = $raw.Trim([char]0xFEFF, ' ', "`r", "`n", "`t").ToLowerInvariant()
            Remove-Item $trig -Force -ErrorAction SilentlyContinue
            "`n==== $(Get-Date) trigger: $what" | Out-File $log -Append -Encoding utf8
            Write-Host "`n==== $(Get-Date) trigger: $what"
            try {
                switch ($what) {
                    "build" { & "$PSScriptRoot\run-all.ps1" -NoPause; "see run-all.log" | Out-File $log -Append -Encoding utf8 }
                    "diag"  { & "$PSScriptRoot\diag.ps1"; "diag written to diag.log" | Out-File $log -Append -Encoding utf8 }
                    "wipe"  { & "$PSScriptRoot\run-all.ps1" -NoPause -WipeEmulator; "see run-all.log" | Out-File $log -Append -Encoding utf8 }
                    default { "ignored: $what" | Out-File $log -Append -Encoding utf8; Write-Host "ignored: $what" }
                }
            } catch {
                "trigger failed: $_" | Out-File $log -Append -Encoding utf8
                Write-Host "trigger failed: $_" -ForegroundColor Red
            }
            "==== done" | Out-File $log -Append -Encoding utf8
        }
    }
    Start-Sleep -Seconds 3
}
