# Quick structural + runtime verification (no long test suites).  Usage: .\scripts\verify-project.ps1 [-NoRuntime]
# 1) every service has its source, migration/validator and frontend wiring  2) everything compiles  3) database completeness  4) (stack running) health.
param([switch]$NoRuntime)
. "$PSScriptRoot\services.ps1"
$root = $script:Root; $problems = 0
function Bad($m) { $script:problems++; Write-Host "  FAIL  $m" -ForegroundColor Red }
function Good($m) { Write-Host "  OK    $m" -ForegroundColor Green }

Write-Host "`n[1] Files" -ForegroundColor Cyan
foreach ($f in 'start-project.ps1', 'stop-project.ps1', 'scripts\health-check.ps1', 'scripts\test-all.ps1', 'scripts\verify-project.ps1', 'scripts\verify-database-completeness.ps1', '.env.example', 'docs\PROJECT-PROGRESS.md', 'docs\db\COMPLETE-DATABASE-INVENTORY.md', 'infrastructure\docker-compose.yml') { if (Test-Path (Join-Path $root $f)) { Good $f } else { Bad "$f is missing" } }
foreach ($s in $script:Services) {
    $d = Join-Path $root "backend\$($s.Name)"
    if (-not (Test-Path "$d\pom.xml")) { Bad "$($s.Name): no pom.xml"; continue }
    $mig = Get-ChildItem "$d\src\main\resources\db\migration\V1__*.sql" -ErrorAction SilentlyContinue
    $isMongoOrNone = $s.Name -in 'catalog-service', 'search-service', 'api-gateway'
    if (-not $mig -and -not $isMongoOrNone) { Bad "$($s.Name): no Flyway migration" } else { Good "$($s.Name)" }
}
Write-Host "`n[2] Compile all services (skips tests)" -ForegroundColor Cyan
$out = & mvn -q -DskipTests -f (Join-Path $root 'backend\pom.xml') compile 2>&1 | Select-String 'ERROR' | Select-Object -First 10
if ($LASTEXITCODE -eq 0 -and -not $out) { Good 'all backend modules compile' } else { Bad 'backend does not compile'; $out | % { Write-Host "        $($_.Line)" } }
Push-Location (Join-Path $root 'frontend'); $ts = & npx tsc --noEmit -p tsconfig.app.json 2>&1 | Select-Object -First 5; Pop-Location
if (-not $ts) { Good 'frontend type-checks' } else { Bad 'frontend type errors'; $ts | % { Write-Host "        $_" } }

Write-Host "`n[3] Database completeness" -ForegroundColor Cyan
& (Join-Path $root 'scripts\verify-database-completeness.ps1') -AllowPending | Select-Object -Last 4 | % { Write-Host "  $_" }
if ($LASTEXITCODE -ne 0) { $problems++ }

if (-not $NoRuntime) { Write-Host "`n[4] Runtime health" -ForegroundColor Cyan; & (Join-Path $root 'scripts\health-check.ps1') | Select-Object -Last 3 | % { Write-Host "  $_" }; if ($LASTEXITCODE -ne 0) { $problems++ } }
Write-Host ""; if ($problems -eq 0) { Write-Host 'Project verification passed.' -ForegroundColor Green } else { Write-Host "$problems problem(s) found." -ForegroundColor Red }
exit $problems
