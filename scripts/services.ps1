# Shared service catalogue for start-project / stop-project / health-check (dot-source this file).
$script:Root = Split-Path -Parent $PSScriptRoot

# name, port, startup stage (lower stages must be healthy before the next one starts), profile (core = sign-in + catalogue, commerce = + shopping, all = everything)
$script:Services = @(
    @{ Name = 'authorization-service';   Port = 8102; Stage = 1; Profile = 'core' }
    @{ Name = 'identity-service';        Port = 8101; Stage = 1; Profile = 'core' }
    @{ Name = 'platform-config-service'; Port = 8118; Stage = 1; Profile = 'core' }
    @{ Name = 'admin-service';           Port = 8103; Stage = 2; Profile = 'core' }
    @{ Name = 'seller-service';          Port = 8104; Stage = 2; Profile = 'core' }
    @{ Name = 'catalog-service';         Port = 8105; Stage = 2; Profile = 'core' }
    @{ Name = 'customer-service';        Port = 8108; Stage = 2; Profile = 'core' }
    @{ Name = 'inventory-service';       Port = 8106; Stage = 2; Profile = 'commerce' }
    @{ Name = 'pricing-service';         Port = 8119; Stage = 2; Profile = 'commerce' }
    @{ Name = 'guest-service';           Port = 8107; Stage = 2; Profile = 'all' }
    @{ Name = 'cart-service';            Port = 8109; Stage = 3; Profile = 'commerce' }
    @{ Name = 'order-service';           Port = 8110; Stage = 3; Profile = 'commerce' }
    @{ Name = 'payment-service';         Port = 8111; Stage = 3; Profile = 'commerce' }
    @{ Name = 'shipping-service';        Port = 8112; Stage = 3; Profile = 'commerce' }
    @{ Name = 'returns-service';         Port = 8113; Stage = 3; Profile = 'commerce' }
    @{ Name = 'settlement-service';      Port = 8114; Stage = 3; Profile = 'commerce' }
    @{ Name = 'notification-service';    Port = 8115; Stage = 4; Profile = 'all' }
    @{ Name = 'audit-service';           Port = 8116; Stage = 4; Profile = 'all' }
    @{ Name = 'search-service';          Port = 8117; Stage = 4; Profile = 'all' }
    @{ Name = 'loyalty-service';         Port = 8120; Stage = 4; Profile = 'all' }
    @{ Name = 'support-service';         Port = 8121; Stage = 4; Profile = 'all' }
    @{ Name = 'analytics-service';       Port = 8122; Stage = 4; Profile = 'all' }
    @{ Name = 'api-gateway';             Port = 8090; Stage = 5; Profile = 'core' }
)
$script:Databases = 'identity_db', 'authorization_db', 'admin_management_db', 'seller_management_db', 'inventory_db', 'guest_db', 'customer_db', 'cart_db', 'order_db', 'payment_db', 'shipping_db', 'returns_refunds_db', 'finance_settlement_db', 'notification_db', 'audit_db', 'platform_config_db', 'pricing_db', 'loyalty_db', 'support_db', 'analytics_db'
$script:Containers = 'redis', 'kafka', 'opensearch', 'mailpit', 'minio'

function Read-EnvFile {
    $h = @{}; $p = Join-Path $script:Root '.env'
    if (-not (Test-Path $p)) { return $h }
    Get-Content $p | % { $_ = $_.TrimStart([char]0xFEFF); if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$') { $h[$Matches[1]] = $Matches[2].Trim().Trim('"') } }
    $h
}
function Test-Port($port, $timeoutMs = 800) {
    try { $c = New-Object Net.Sockets.TcpClient; $r = $c.BeginConnect('127.0.0.1', $port, $null, $null); $ok = $r.AsyncWaitHandle.WaitOne($timeoutMs) -and $c.Connected; $c.Close(); $ok } catch { $false }
}
function Get-Health($port) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try { $r = Invoke-WebRequest "http://127.0.0.1:$port/actuator/health" -UseBasicParsing -TimeoutSec 4
        # Windows PowerShell 5.1 returns the body of an application/vnd.*+json response as a byte array, so decode before matching
        $body = if ($r.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($r.Content) } else { [string]$r.Content }
        [pscustomobject]@{ Up = ($r.StatusCode -eq 200 -and $body -match '"UP"'); Ms = $sw.ElapsedMilliseconds } }
    catch { [pscustomobject]@{ Up = $false; Ms = $sw.ElapsedMilliseconds } }
}
