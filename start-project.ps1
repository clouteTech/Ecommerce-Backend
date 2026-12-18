<#
  Starts the whole MarketHub application.  Usage:  .\start-project.ps1  [-Profile all|commerce|core]  [-Rebuild]  [-NoFrontend]  [-HeapMb 256]
  Needs only: local PostgreSQL + MongoDB services running, Docker running, and credentials in .env.
  It never deletes databases or Docker volumes. Re-running it is safe (services that already listen are left alone).
#>
param([ValidateSet('all', 'commerce', 'core')][string]$Profile = 'all', [switch]$Rebuild, [switch]$NoFrontend, [int]$HeapMb = 256, [int]$StageTimeoutSec = 240)
$ErrorActionPreference = 'Continue'   # native tools (java, docker, mvn) write progress to stderr, which Windows PowerShell 5.1 treats as errors under 'Stop'; every step checks its own result
. "$PSScriptRoot\scripts\services.ps1"
$root = $script:Root; $run = Join-Path $root '.run'; $pids = Join-Path $run 'pids'
New-Item -ItemType Directory -Force $run, $pids | Out-Null
function Step($m) { Write-Host "`n== $m" -ForegroundColor Cyan }
function Ok($m) { Write-Host "  OK    $m" -ForegroundColor Green }
function Fail($m) { Write-Host "  FAIL  $m" -ForegroundColor Red; exit 1 }

Step '1/9 Tools'
foreach ($t in 'java', 'mvn', 'node', 'npm', 'docker') { if (-not (Get-Command $t -ErrorAction SilentlyContinue)) { Fail "$t was not found on PATH" } }
$jv = (& java -version 2>&1 | Select-Object -First 1).ToString(); if ($jv -notmatch '"(2[1-9]|[3-9]\d)') { Fail "Java 21 or newer is required (found: $jv)" }
Ok "java, maven, node, npm, docker present ($jv)"
& docker info *> $null; if ($LASTEXITCODE -ne 0) { Fail 'Docker is installed but not running. Start Docker Desktop and run this again.' }
Ok 'Docker engine is running'

Step '2/9 Configuration (.env)'
$envv = Read-EnvFile
if ($envv.Count -eq 0) { Fail 'No .env file. Copy .env.example to .env and fill in the values (see the comments in it).' }
$need = 'POSTGRES_PASSWORD', 'JWT_SECRET', 'DATA_ENCRYPTION_KEY', 'INTERNAL_API_KEY', 'SEED_PASSWORD', 'SEED_TOTP_SECRET', 'MINIO_ROOT_USER', 'MINIO_ROOT_PASSWORD', 'PAYMENT_WEBHOOK_SECRET'
$missing = $need | ? { -not $envv[$_] -or $envv[$_] -match '^(change-me|CHANGE_ME|<)' }
if ($missing) { Fail ("These .env values are missing or still placeholders: " + ($missing -join ', ')) }
if ($envv['JWT_SECRET'].Length -lt 32) { Fail 'JWT_SECRET must be at least 32 characters' }
if ($envv['INTERNAL_API_KEY'].Length -lt 16) { Fail 'INTERNAL_API_KEY must be at least 16 characters' }
if ($envv['PAYMENT_PROVIDER'] -and $envv['PAYMENT_PROVIDER'] -ne 'LOCAL_TEST') { Fail "PAYMENT_PROVIDER=$($envv['PAYMENT_PROVIDER']) has no adapter in this build; use LOCAL_TEST" }
Ok ".env has all $($need.Count) required values (not printed)"
foreach ($k in $envv.Keys) { [Environment]::SetEnvironmentVariable($k, $envv[$k], 'Process') }
# small connection pools: 20 services share one PostgreSQL (default limit 100 connections)
[Environment]::SetEnvironmentVariable('SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE', '3', 'Process'); [Environment]::SetEnvironmentVariable('SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE', '1', 'Process'); [Environment]::SetEnvironmentVariable('DB_POOL_MAX', '3', 'Process')

Step '3/9 Local PostgreSQL and MongoDB (existing Windows services, not touched)'
if (-not (Test-Port 5432)) { Fail 'PostgreSQL is not listening on 5432. Start the PostgreSQL Windows service.' }
if (-not (Test-Port 27017)) { Fail 'MongoDB is not listening on 27017. Start the MongoDB Windows service.' }
$env:PGPASSWORD = $envv['POSTGRES_PASSWORD']; $pgUser = if ($envv['POSTGRES_USER']) { $envv['POSTGRES_USER'] } else { 'postgres' }
if (-not (Get-Command psql -ErrorAction SilentlyContinue)) { Fail 'psql was not found on PATH (it ships with PostgreSQL)' }
$have = & psql -h localhost -U $pgUser -d postgres -tAc "select datname from pg_database" 2>&1
if ($LASTEXITCODE -ne 0) { Fail "Cannot sign in to PostgreSQL as '$pgUser' (check POSTGRES_PASSWORD in .env): $have" }
foreach ($db in $script:Databases) { if ($have -notcontains $db) { & psql -h localhost -U $pgUser -d postgres -qc "create database $db" | Out-Null; Ok "created database $db" } }
Ok "PostgreSQL reachable; $($script:Databases.Count) service databases present (existing data kept)"
Ok 'MongoDB reachable (collections are created by catalog-service on start)'

Step '4/9 Docker infrastructure (Redis, Kafka, OpenSearch, Mailpit, MinIO)'
$eap = $ErrorActionPreference; $ErrorActionPreference = 'Continue'   # docker writes progress to stderr (an error in Windows PowerShell 5.1)
& docker compose -f (Join-Path $root 'infrastructure\docker-compose.yml') --env-file (Join-Path $root '.env') up -d 2>&1 | Out-Null
$ErrorActionPreference = $eap
if ($LASTEXITCODE -ne 0) { Fail 'docker compose could not start the infrastructure (run it manually to see the error)' }
$deadline = (Get-Date).AddSeconds(240)
foreach ($c in $script:Containers) {
    while ($true) {
        $id = (& docker ps -q --filter "label=com.docker.compose.service=$c" | Select-Object -First 1)
        $state = if ($id) { (& docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' $id) } else { 'missing' }
        if ($state -in 'healthy', 'running') { Ok "$c $state"; break }
        if ((Get-Date) -gt $deadline) { Fail "$c did not become healthy in time (state: $state). Run: docker compose -f infrastructure/docker-compose.yml logs $c" }
        Start-Sleep 3
    }
}

Step '5/9 Build'
$jars = $script:Services | % { Get-ChildItem (Join-Path $root "backend\$($_.Name)\target\*.jar") -ErrorAction SilentlyContinue | ? { $_.Name -notmatch 'original|plain' } | Select-Object -First 1 }
if ($Rebuild -or ($jars | ? { -not $_ }).Count -gt 0 -or $jars.Count -lt $script:Services.Count) {
    $busy = $script:Services | ? { Test-Port $_.Port }
    if ($busy) { Fail ("Services are already running ($(($busy | % Name) -join ', ')); stop them (.\stop-project.ps1) before rebuilding because Windows locks running jars.") }
    Write-Host '  building all backend services (first run takes a few minutes)...'
    & mvn -q -DskipTests -f (Join-Path $root 'backend\pom.xml') package 2>&1 | Select-String 'ERROR' | Select-Object -First 15 | % { Write-Host "  $($_.Line)" -ForegroundColor Red }
    if ($LASTEXITCODE -ne 0) { Fail 'Maven build failed' }
}
Ok 'all service jars present'

Step "6/9 Backend services (profile: $Profile)"
$include = switch ($Profile) { 'core' { 'core' } 'commerce' { 'core', 'commerce' } default { 'core', 'commerce', 'all' } }
$selected = $script:Services | ? { $include -contains $_.Profile }
foreach ($stage in ($selected | % Stage | Sort-Object -Unique)) {
    $batch = $selected | ? { $_.Stage -eq $stage }
    foreach ($s in $batch) {
        if (Test-Port $s.Port) { Ok "$($s.Name) already listening on $($s.Port)"; continue }
        $jar = Get-ChildItem (Join-Path $root "backend\$($s.Name)\target\*.jar") | ? { $_.Name -notmatch 'original|plain' } | Select-Object -First 1
        $p = Start-Process java -ArgumentList "-Xmx${HeapMb}m", '-XX:+UseSerialGC', '-jar', $jar.FullName -RedirectStandardOutput (Join-Path $run "$($s.Name).log") -RedirectStandardError (Join-Path $run "$($s.Name).err") -WindowStyle Hidden -PassThru
        Set-Content (Join-Path $pids "$($s.Name).pid") $p.Id
    }
    $end = (Get-Date).AddSeconds($StageTimeoutSec); $pending = $batch
    while ($pending -and (Get-Date) -lt $end) { $pending = @($pending | ? { -not (Get-Health $_.Port).Up }); if ($pending) { Start-Sleep 3 } }
    if ($pending) { foreach ($s in $pending) { Write-Host "  FAIL  $($s.Name) is not healthy; last log lines:" -ForegroundColor Red; Get-Content (Join-Path $run "$($s.Name).log") -Tail 6 -ErrorAction SilentlyContinue | % { Write-Host "        $_" } }; Fail "stage $stage did not become healthy" }
    Ok ("stage $stage healthy: " + (($batch | % Name) -join ', '))
}

Step '7/9 Frontend'
$fe = Join-Path $root 'frontend'
if (-not $NoFrontend) {
    if (-not (Test-Path (Join-Path $fe 'node_modules'))) { Write-Host '  installing npm packages...'; Push-Location $fe; & npm install --no-audit --no-fund 2>&1 | Out-Null; Pop-Location }
    if (Test-Port 5173) { Ok 'frontend already on 5173' } else {
        $p = Start-Process cmd -ArgumentList '/c', 'npm run dev -- --host 0.0.0.0 --port 5173' -WorkingDirectory $fe -RedirectStandardOutput (Join-Path $run 'frontend.log') -RedirectStandardError (Join-Path $run 'frontend.err') -WindowStyle Hidden -PassThru
        Set-Content (Join-Path $pids 'frontend.pid') $p.Id
        $end = (Get-Date).AddSeconds(90); while (-not (Test-Port 5173) -and (Get-Date) -lt $end) { Start-Sleep 2 }
        if (-not (Test-Port 5173)) { Fail 'the frontend did not start (see .run\frontend.err)' }
        Ok 'frontend started'
    }
} else { Write-Host '  skipped (-NoFrontend)' }

Step '8/9 Health'
& (Join-Path $root 'scripts\health-check.ps1') -Profile $Profile
Step '9/9 Ready'
Write-Host @"

  Storefront (guests and customers)  http://localhost:5173
  Sign in                             http://localhost:5173/login
  API gateway                         http://localhost:8090
  Mailpit (all outgoing email)        http://localhost:8025
  MinIO console (files)               http://localhost:9001
  OpenSearch                          http://localhost:9200

  Sample accounts (password = SEED_PASSWORD in .env; admins also need the authenticator code from SEED_TOTP_SECRET):
    superadmin, admin01, abc_electronics (seller), metro_digital (seller), rahul_k and priya_n (customers)

  Stop everything (data is kept):     .\stop-project.ps1
"@ -ForegroundColor Green
