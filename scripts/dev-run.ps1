param([string[]]$Names = @('authorization-service','identity-service','admin-service','seller-service','catalog-service','inventory-service','pricing-service','customer-service','cart-service','order-service','payment-service','shipping-service','returns-service','settlement-service','notification-service','audit-service','search-service','loyalty-service','support-service','analytics-service','platform-config-service','guest-service','api-gateway'))
# Dev helper: loads .env into this process and starts the given service jars in the background (logs in .run/).
$root = Split-Path $PSScriptRoot -Parent
Get-Content "$root\.env" | ? { $_ -match '^\s*[^#=\s]+=' } | % { $k,$v = $_ -split '=',2; [Environment]::SetEnvironmentVariable($k.Trim(), $v.Trim().Trim('"'), 'Process') }
[Environment]::SetEnvironmentVariable('DB_POOL_MAX','3','Process'); [Environment]::SetEnvironmentVariable('SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE','3','Process'); [Environment]::SetEnvironmentVariable('SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE','1','Process')
New-Item -ItemType Directory -Force "$root\.run" | Out-Null
$map = @{ 'authorization-service'=8102; 'identity-service'=8101; 'admin-service'=8103; 'seller-service'=8104; 'catalog-service'=8105; 'inventory-service'=8106; 'pricing-service'=8119; 'customer-service'=8108; 'cart-service'=8109; 'order-service'=8110; 'payment-service'=8111; 'shipping-service'=8112; 'returns-service'=8113; 'settlement-service'=8114; 'notification-service'=8115; 'audit-service'=8116; 'search-service'=8117; 'loyalty-service'=8120; 'support-service'=8121; 'analytics-service'=8122; 'platform-config-service'=8118; 'guest-service'=8107; 'api-gateway'=8090 }
foreach ($n in $Names) {
  $port = $map[$n]
  if (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) { Write-Host "$n already on $port"; continue }
  $jar = Get-ChildItem "$root\backend\$n\target\*.jar" | ? { $_.Name -notmatch 'original|plain' } | Select-Object -First 1
  Start-Process java -ArgumentList '-Xmx300m','-jar',$jar.FullName -RedirectStandardOutput "$root\.run\$n.log" -RedirectStandardError "$root\.run\$n.err" -WindowStyle Hidden
  Write-Host "started $n"
}