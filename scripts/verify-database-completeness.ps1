# Compares the approved inventory (docs/db/COMPLETE-DATABASE-INVENTORY.md) with the live PostgreSQL and MongoDB schemas.
# Usage: .\scripts\verify-database-completeness.ps1 [-AllowPending]
# Exit code = number of problems (missing/mismatching objects, plus pending services unless -AllowPending).
param([switch]$AllowPending)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envv = @{}
Get-Content (Join-Path $root '.env') | % { $_ = $_.TrimStart([char]0xFEFF); if ($_ -match '^[A-Za-z_]+=') { $k, $v = $_ -split '=', 2; $envv[$k.Trim()] = $v.Trim() } }
$env:PGPASSWORD = $envv['POSTGRES_PASSWORD']
$pgHost = if ($envv['POSTGRES_HOST']) { $envv['POSTGRES_HOST'] } else { 'localhost' }
$pgUser = if ($envv['POSTGRES_USER']) { $envv['POSTGRES_USER'] } else { 'postgres' }
$mongoUri = if ($envv['MONGO_URI']) { $envv['MONGO_URI'] } else { 'mongodb://localhost:27017' }

$text = Get-Content (Join-Path $root 'docs\db\COMPLETE-DATABASE-INVENTORY.md') -Raw
$block = [regex]::Match($text, '(?s)INVENTORY:BEGIN.*?\n(.*?)<!-- INVENTORY:END').Groups[1].Value
$rows = foreach ($l in ($block -split "`n")) {
    if ($l -match '^\|\s*([a-z_]+_db)\s*\|\s*(pg|mongo)\s*\|\s*([a-z_]+)\s*\|\s*(\d+)\s*\|\s*(\d+)\s*\|\s*(DONE|PENDING)\s*\|') {
        [pscustomobject]@{ Db = $Matches[1]; Store = $Matches[2]; Table = $Matches[3]; Approved = [int]$Matches[4]; Added = [int]$Matches[5]; Status = $Matches[6] }
    }
}
if (-not $rows) { throw 'Could not parse the inventory table' }
$problems = 0; $okCount = 0; $pending = 0; $approvedCols = 0; $implCols = 0; $approvedTables = 0; $implTables = 0
function Bad($m) { $script:problems++; Write-Host "  MISSING/DIFFERENT  $m" -ForegroundColor Red }

foreach ($g in ($rows | Group-Object Db)) {
    $db = $g.Name; $store = $g.Group[0].Store
    $pend = @($g.Group | ? { $_.Status -eq 'PENDING' })
    $approvedTables += @($g.Group | ? { $_.Approved -gt 0 }).Count; $approvedCols += ($g.Group | Measure-Object Approved -Sum).Sum
    if ($pend.Count -eq $g.Group.Count) {
        $pending += $g.Group.Count
        Write-Host "[$db] NOT IMPLEMENTED yet ($($g.Group.Count) tables/collections pending)" -ForegroundColor Yellow
        if (-not $AllowPending) { $script:problems += $g.Group.Count }
        continue
    }
    Write-Host "[$db] ($store)" -ForegroundColor Cyan
    if ($store -eq 'pg') {
        $q = "select table_name, count(*) from information_schema.columns where table_schema='public' and table_name<>'flyway_schema_history' group by 1"
        $out = & psql -h $pgHost -U $pgUser -d $db -t -A -F '|' -c $q 2>&1
        if ($LASTEXITCODE -ne 0) { Bad "database $db is not reachable: $out"; continue }
        $act = @{}; foreach ($o in $out) { $p = "$o".Split('|'); if ($p.Count -eq 2) { $act[$p[0]] = [int]$p[1] } }
        foreach ($t in $g.Group) {
            $exp = $t.Approved + $t.Added
            if (-not $act.ContainsKey($t.Table)) { Bad "$db.$($t.Table) table missing"; continue }
            if ($act[$t.Table] -ne $exp) { Bad "$db.$($t.Table) has $($act[$t.Table]) columns, inventory says $exp ($($t.Approved) approved + $($t.Added) added)"; continue }
            $okCount++; if ($t.Approved -gt 0) { $implTables++ }; $implCols += $t.Approved
            Write-Host "  ok  $($t.Table): $exp columns" -ForegroundColor Green
        }
        foreach ($k in $act.Keys) { if (-not ($g.Group.Table -contains $k)) { Bad "$db.$k exists in the database but not in the inventory (undocumented table)" } }
        # constraint / index sanity: every table must have a primary key (junction tables a composite one)
        $nopk = & psql -h $pgHost -U $pgUser -d $db -t -A -c "select c.relname from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relkind='r' and c.relname<>'flyway_schema_history' and not exists (select 1 from pg_constraint k where k.conrelid=c.oid and k.contype='p')"
        foreach ($t in $nopk) { if ("$t".Trim()) { Bad "$db.$t has no primary key" } }
    } else {
        $json = & node (Join-Path $PSScriptRoot 'tools\mongo-inspect.mjs') $db 2>&1
        if ($LASTEXITCODE -ne 0) { Bad "MongoDB database $db is not reachable: $json"; continue }
        $cols = ($json | ConvertFrom-Json)
        foreach ($t in $g.Group) {
            $c = $cols.PSObject.Properties[$t.Table]
            if (-not $c) { Bad "$db.$($t.Table) collection missing"; continue }
            if (-not $c.Value.validator) { Bad "$db.$($t.Table) has no `$jsonSchema validator"; continue }
            $okCount++; $implTables++; $implCols += $t.Approved
            Write-Host "  ok  $($t.Table): validator + $(@($c.Value.indexes).Count) indexes" -ForegroundColor Green
        }
        $uniq = @{ product_variants = 'sku_1'; categories = 'slug_1'; seller_offers = 'variantId_1' }
        foreach ($k in $uniq.Keys) { $c = $cols.PSObject.Properties[$k]; if ($c -and -not (@($c.Value.indexes) | ? { $_.name -eq $uniq[$k] -and $_.unique })) { Bad "$db.$k is missing unique index $($uniq[$k])" } }
    }
}
Write-Host ""
Write-Host "Approved tables/collections: $approvedTables | implemented and verified: $implTables | pending: $pending"
Write-Host "Approved columns/fields (counts): $approvedCols | in verified tables: $implCols"
if ($problems -eq 0) { Write-Host 'Database completeness: OK for everything implemented.' -ForegroundColor Green } else { Write-Host "Database completeness: $problems problem(s)." -ForegroundColor Red }
exit $problems
