# Runs every automated check once and prints an honest summary.  Usage: .\scripts\test-all.ps1 [-SkipBrowser] [-SkipUnit]
# Needs the stack running (.\start-project.ps1). Nothing is reported as passed unless it actually ran and exited with 0.
param([switch]$SkipBrowser, [switch]$SkipUnit)
$root = Split-Path -Parent $PSScriptRoot; $results = [ordered]@{}
function Run($name, [scriptblock]$sb) {
    Write-Host "`n===== $name =====" -ForegroundColor Cyan; $sw = [Diagnostics.Stopwatch]::StartNew()
    try { & $sb; $code = $LASTEXITCODE } catch { Write-Host $_.Exception.Message -ForegroundColor Red; $code = 1 }
    $results[$name] = [pscustomobject]@{ Code = $code; Sec = [int]$sw.Elapsed.TotalSeconds }
}
if (-not $SkipUnit) {
    Run 'Backend compile + unit tests (mvn test)' { & mvn -q -f "$root\backend\pom.xml" test 2>&1 | Select-String 'Tests run:|FAIL|ERROR' | Select-Object -Last 15 | % { Write-Host $_.Line } ; $global:LASTEXITCODE = $(if ($LASTEXITCODE) { $LASTEXITCODE } else { 0 }) }
    Run 'Frontend unit tests (Vitest)' { Push-Location "$root\frontend"; & npx vitest run 2>&1 | Select-String 'Test Files|Tests |FAIL' | % { Write-Host $_.Line }; Pop-Location }
    Run 'Frontend type-check + production build' { Push-Location "$root\frontend"; & npm run build 2>&1 | Select-Object -Last 3 | % { Write-Host $_ }; Pop-Location }
}
Run 'Health of all services and infrastructure' { & "$root\scripts\health-check.ps1" | Out-Null; if ($LASTEXITCODE) { & "$root\scripts\health-check.ps1" } }
Run 'Database completeness' { & "$root\scripts\verify-database-completeness.ps1" -AllowPending | Select-Object -Last 4 }
foreach ($s in 'test-auth', 'test-authz', 'test-admin', 'test-seller', 'test-catalog', 'test-commerce') {
    Start-Sleep -Seconds 20 # let the gateway's sign-in rate-limit bucket refill between suites
    Run "HTTP suite: $s" { & "$root\scripts\$s.ps1" 2>&1 | Select-String 'FAIL|Result' | % { Write-Host $_.Line } }
}
if (-not $SkipBrowser) { Run 'Browser end-to-end (Playwright)' { Push-Location "$root\frontend"; & npx playwright test 2>&1 | Select-String 'passed|failed|flaky|^\s+x ' | % { Write-Host $_.Line }; Pop-Location } }

Write-Host "`n===== SUMMARY =====" -ForegroundColor Cyan; $fail = 0
foreach ($k in $results.Keys) { $r = $results[$k]; if ($r.Code -eq 0) { Write-Host ("  PASS  {0}  ({1}s)" -f $k, $r.Sec) -ForegroundColor Green } else { $fail++; Write-Host ("  FAIL  {0}  (exit {1})" -f $k, $r.Code) -ForegroundColor Red } }
Write-Host ""; if ($fail -eq 0) { Write-Host 'All checks passed.' -ForegroundColor Green } else { Write-Host "$fail check group(s) failed." -ForegroundColor Red }
exit $fail
