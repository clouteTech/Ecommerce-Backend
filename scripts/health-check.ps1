# Checks every part of the stack.  Usage: .\scripts\health-check.ps1 [-Profile all|commerce|core]   Exit code = number of unhealthy items.
param([ValidateSet('all', 'commerce', 'core')][string]$Profile = 'all')
. "$PSScriptRoot\services.ps1"
$envv = Read-EnvFile; $bad = 0
$include = switch ($Profile) { 'core' { 'core' } 'commerce' { 'core', 'commerce' } default { 'core', 'commerce', 'all' } }
Write-Host "`nBackend services" -ForegroundColor Cyan
foreach ($s in ($script:Services | ? { $include -contains $_.Profile })) {
    $h = Get-Health $s.Port
    if ($h.Up) { Write-Host ("  UP    {0,-26} :{1}  {2} ms" -f $s.Name, $s.Port, $h.Ms) -ForegroundColor Green } else { $bad++; Write-Host ("  DOWN  {0,-26} :{1}" -f $s.Name, $s.Port) -ForegroundColor Red }
}
Write-Host "`nInfrastructure" -ForegroundColor Cyan
function Row($name, $up, $detail) { if ($up) { Write-Host ("  UP    {0,-26} {1}" -f $name, $detail) -ForegroundColor Green } else { $script:bad++; Write-Host ("  DOWN  {0,-26} {1}" -f $name, $detail) -ForegroundColor Red } }
Row 'PostgreSQL (local)' (Test-Port 5432) ':5432'
Row 'MongoDB (local)' (Test-Port 27017) ':27017'
Row 'Redis' (Test-Port 6379) ':6379'
Row 'Kafka' (Test-Port 9092) ':9092'
try { $os = Invoke-RestMethod 'http://127.0.0.1:9200/_cluster/health' -TimeoutSec 4; Row 'OpenSearch' ($os.status -in 'green', 'yellow') "status $($os.status)" } catch { Row 'OpenSearch' $false ':9200' }
try { Invoke-WebRequest 'http://127.0.0.1:9000/minio/health/live' -UseBasicParsing -TimeoutSec 4 | Out-Null; Row 'MinIO' $true ':9000' } catch { Row 'MinIO' $false ':9000' }
try { Invoke-WebRequest 'http://127.0.0.1:8025/livez' -UseBasicParsing -TimeoutSec 4 | Out-Null; Row 'Mailpit' $true ':8025 (web) :1025 (SMTP)' } catch { Row 'Mailpit' (Test-Port 8025) ':8025' }
Row 'Frontend' (Test-Port 5173) 'http://localhost:5173'
if ($envv['POSTGRES_PASSWORD'] -and (Get-Command psql -ErrorAction SilentlyContinue)) {
    $env:PGPASSWORD = $envv['POSTGRES_PASSWORD']; $user = if ($envv['POSTGRES_USER']) { $envv['POSTGRES_USER'] } else { 'postgres' }
    $n = (& psql -h localhost -U $user -d postgres -tAc "select count(*) from pg_stat_activity" 2>$null); if ($n) { Write-Host "`nPostgreSQL connections in use: $n of 100" }
}
Write-Host ""; if ($bad -eq 0) { Write-Host 'Everything is healthy.' -ForegroundColor Green } else { Write-Host "$bad item(s) are not healthy." -ForegroundColor Red }
exit $bad
