<#
  Stops what start-project.ps1 started.  Usage:  .\stop-project.ps1  [-KeepInfra]
  Only processes recorded in .run\pids (and still running this project's jar / dev server) are stopped, so other Java or Node programs are never touched.
  Databases (PostgreSQL, MongoDB) and Docker volumes are NOT touched: containers are stopped, not removed, and no volume is deleted.
#>
param([switch]$KeepInfra)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\scripts\services.ps1"
$root = $script:Root; $pids = Join-Path $root '.run\pids'
function Stop-Tree($processId) { Get-CimInstance Win32_Process -Filter "ParentProcessId=$processId" | % { Stop-Tree $_.ProcessId }; Stop-Process -Id $processId -Force -ErrorAction SilentlyContinue }

Write-Host '== Stopping application processes' -ForegroundColor Cyan
$stopped = 0
foreach ($f in Get-ChildItem $pids -Filter *.pid -ErrorAction SilentlyContinue) {
    $name = $f.BaseName; $id = [int](Get-Content $f.FullName -ErrorAction SilentlyContinue)
    $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$id" -ErrorAction SilentlyContinue
    if ($proc -and ($proc.CommandLine -match [regex]::Escape($root) -or $proc.CommandLine -match 'npm run dev|vite')) { Stop-Tree $id; $stopped++; Write-Host "  stopped $name (pid $id)" }
    else { Write-Host "  $name was not running" }
    Remove-Item $f.FullName -Force
}
# services started by an earlier session / dev-run.ps1 have no pid file: stop the ones listening on this project's ports whose command line is this project's jar
foreach ($s in $script:Services + @(@{ Name = 'frontend'; Port = 5173 })) {
    $c = Get-NetTCPConnection -LocalPort $s.Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($c) { $p = Get-CimInstance Win32_Process -Filter "ProcessId=$($c.OwningProcess)"; if ($p.CommandLine -match [regex]::Escape($root) -or ($s.Name -eq 'frontend' -and $p.CommandLine -match 'vite|node')) { Stop-Tree $c.OwningProcess; $stopped++; Write-Host "  stopped $($s.Name) on port $($s.Port)" } else { Write-Host "  port $($s.Port) is used by another program ($($p.Name)); left alone" -ForegroundColor Yellow } }
}
Write-Host "  $stopped process(es) stopped"

if (-not $KeepInfra) {
    Write-Host '== Stopping Docker infrastructure (volumes kept)' -ForegroundColor Cyan
    $ErrorActionPreference = 'Continue'   # docker writes progress to stderr, which Windows PowerShell 5.1 would turn into an error
    & docker compose -f (Join-Path $root 'infrastructure\docker-compose.yml') --env-file (Join-Path $root '.env') stop 2>&1 | Out-Null
    Write-Host '  Redis, Kafka, OpenSearch, Mailpit and MinIO stopped; their data volumes are preserved'
}
Write-Host "`nDone. PostgreSQL and MongoDB were not touched; no data was deleted." -ForegroundColor Green
