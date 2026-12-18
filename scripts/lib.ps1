# Shared helpers for the HTTP test scripts (dot-source this file).
$ErrorActionPreference = 'Stop'
$script:Root = Split-Path -Parent $PSScriptRoot
$script:Env = @{}
Get-Content (Join-Path $script:Root '.env') | % { $_ = $_.TrimStart([char]0xFEFF); if ($_ -match '^[A-Za-z_]+=') { $k, $v = $_ -split '=', 2; $script:Env[$k.Trim()] = $v.Trim() } }
$script:pass = 0; $script:fail = 0

function Call($method, $path, $body = $null, $session = $null, $token = $null, $headers = $null, [switch]$Ajax) {
    # The Gateway rate-limits /api/auth/* (2 req/s, burst 20 per IP): pace test traffic so the suites measure behaviour, not the limiter.
    if ($path -like '/api/auth/*') { Start-Sleep -Milliseconds 400 }
    $h = @{}
    if ($token) { $h['Authorization'] = "Bearer $token" }
    if ($Ajax) { $h['X-Requested-With'] = 'XMLHttpRequest' }
    if ($headers) { $headers.GetEnumerator() | % { $h[$_.Key] = $_.Value } }
    $p = @{ Uri = "$Base$path"; Method = $method; UseBasicParsing = $true; Headers = $h; ContentType = 'application/json' }
    if ($null -ne $body) { $p.Body = ($body | ConvertTo-Json -Compress -Depth 8) }
    if ($session) { $p.WebSession = $session }
    try { $r = Invoke-WebRequest @p; $code = [int]$r.StatusCode; $txt = $r.Content }
    catch {
        if (-not $_.Exception.Response) { throw }
        $code = [int]$_.Exception.Response.StatusCode
        $txt = (New-Object IO.StreamReader($_.Exception.Response.GetResponseStream())).ReadToEnd()
    }
    $json = $null; if ($txt) { try { $json = $txt | ConvertFrom-Json } catch {} }
    [pscustomobject]@{ Code = $code; Json = $json; Text = $txt }
}
function Check($name, $cond, $detail = '') {
    if ($cond) { $script:pass++; Write-Host "  PASS  $name" -ForegroundColor Green }
    else { $script:fail++; Write-Host "  FAIL  $name  $detail" -ForegroundColor Red }
}
function Totp($secret, $offset = 0) {
    $a = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; $bits = ''
    foreach ($c in $secret.ToCharArray()) { $bits += [Convert]::ToString($a.IndexOf($c), 2).PadLeft(5, '0') }
    $key = New-Object byte[] ([math]::Floor($bits.Length / 8))
    for ($i = 0; $i -lt $key.Length; $i++) { $key[$i] = [Convert]::ToByte($bits.Substring($i * 8, 8), 2) }
    $step = [long]([math]::Floor([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() / 30)) + $offset
    $m = [BitConverter]::GetBytes($step); [array]::Reverse($m)
    $h = (New-Object Security.Cryptography.HMACSHA1(, $key)).ComputeHash($m)
    $o = $h[$h.Length - 1] -band 0xf
    $bin = (($h[$o] -band 0x7f) -shl 24) -bor (($h[$o + 1] -band 0xff) -shl 16) -bor (($h[$o + 2] -band 0xff) -shl 8) -bor ($h[$o + 3] -band 0xff)
    '{0:D6}' -f ($bin % 1000000)
}
function MailOtp($to, $notCode = $null) {
    for ($i = 0; $i -lt 30; $i++) {
        $m = (Invoke-RestMethod 'http://localhost:8025/api/v1/messages?limit=20').messages | ? { $_.To[0].Address -eq $to } | Select-Object -First 1
        if ($m) { $full = Invoke-RestMethod "http://localhost:8025/api/v1/message/$($m.ID)"; if ($full.Text -match '(\d{6})' -and $Matches[1] -ne $notCode) { return $Matches[1] } }
        Start-Sleep -Milliseconds 500
    }
    throw "No OTP mail for $to"
}
# Logs in a password-only user and returns the access token.
function LoginToken($id, $pw) { $r = Call POST '/api/auth/login' @{ identifier = $id; password = $pw }; if (-not $r.Json.accessToken) { throw "login failed for ${id}: $($r.Code) $($r.Text)" }; $r.Json.accessToken }
# Logs in a privileged user (password + TOTP). Tries this and the next 30 s window (a TOTP step is accepted once).
function MfaToken($id) {
    $r = Call POST '/api/auth/login' @{ identifier = $id; password = $script:Env['SEED_PASSWORD'] }
    if (-not $r.Json.mfaRequired) { throw "MFA expected for $id" }
    foreach ($off in 0, 1) {
        $v = Call POST '/api/auth/mfa/verify' @{ challengeId = $r.Json.challengeId; code = (Totp $script:Env['SEED_TOTP_SECRET'] $off) }
        if ($v.Json.accessToken) { return $v.Json.accessToken }
        $r = Call POST '/api/auth/login' @{ identifier = $id; password = $script:Env['SEED_PASSWORD'] }
    }
    throw "MFA login failed for $id (TOTP step already used: wait 30s and retry)"
}
function Summary { Write-Host "`nResult: $script:pass passed, $script:fail failed" -ForegroundColor $(if ($script:fail) { 'Red' } else { 'Green' }); exit $script:fail }