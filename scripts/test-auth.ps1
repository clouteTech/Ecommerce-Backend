# End-to-end auth test over real HTTP. Usage:  .\scripts\test-auth.ps1 [-Base http://localhost:8090]
# Needs the stack running (Identity, Redis, Postgres, Mailpit) and .env present.
param([string]$Base = 'http://localhost:8090')
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envMap = @{}
Get-Content (Join-Path $root '.env') | ? { $_ -match '^[A-Za-z_]+=' } | % { $k, $v = $_ -split '=', 2; $envMap[$k.Trim()] = $v.Trim() }
$pw = $envMap['SEED_PASSWORD']; $totpSecret = $envMap['SEED_TOTP_SECRET']
$script:pass = 0; $script:fail = 0

function Call($method, $path, $body = $null, $session = $null, $token = $null, [switch]$Ajax) {
    $h = @{}
    if ($token) { $h['Authorization'] = "Bearer $token" }
    if ($Ajax) { $h['X-Requested-With'] = 'XMLHttpRequest' }
    $p = @{ Uri = "$Base$path"; Method = $method; UseBasicParsing = $true; Headers = $h; ContentType = 'application/json' }
    if ($body) { $p.Body = ($body | ConvertTo-Json -Compress) }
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
function MailOtp($to) {
    for ($i = 0; $i -lt 20; $i++) {
        $msgs = (Invoke-RestMethod 'http://localhost:8025/api/v1/messages?limit=20').messages | ? { $_.To[0].Address -eq $to } | Select-Object -First 1
        if ($msgs) { $m = Invoke-RestMethod "http://localhost:8025/api/v1/message/$($msgs.ID)"; if ($m.Text -match '(\d{6})') { return $Matches[1] } }
        Start-Sleep -Milliseconds 500
    }
    throw "No OTP mail for $to"
}

$stamp = Get-Date -Format 'HHmmss'
$user = "tester$stamp"; $email = "$user@mail.example"; $newPw = 'Str0ngPass1'

Write-Host "`n[1] Registration + email OTP" -ForegroundColor Cyan
$r = Call POST '/api/auth/register' @{ username = $user; email = $email; password = $newPw; userType = 'CUSTOMER'; fullName = 'Test User' }
Check 'register returns 201 + challengeId' ($r.Code -eq 201 -and $r.Json.challengeId) "got $($r.Code) $($r.Text)"
$ch = $r.Json.challengeId
$r = Call POST '/api/auth/register' @{ username = $user; email = $email; password = $newPw; userType = 'CUSTOMER'; fullName = 'Dup' }
Check 'duplicate email rejected (409)' ($r.Code -eq 409)
$r = Call POST '/api/auth/register' @{ username = 'x'; email = 'bad'; password = 'weak'; userType = 'ADMIN'; fullName = '' }
Check 'invalid payload rejected (400 + field errors)' ($r.Code -eq 400 -and $r.Json.fieldErrors)
$r = Call POST '/api/auth/login' @{ identifier = $email; password = $newPw }
Check 'login before verification refused (403)' ($r.Code -eq 403 -and $r.Json.code -eq 'ACCOUNT_NOT_VERIFIED')
$r = Call POST '/api/auth/verify-otp' @{ challengeId = $ch; otp = '000000' }
Check 'wrong OTP rejected (400)' ($r.Code -eq 400 -and $r.Json.code -eq 'OTP_INVALID')
$otp = MailOtp $email
Check 'OTP arrived in Mailpit' ($otp -match '^\d{6}$')
$r = Call POST '/api/auth/verify-otp' @{ challengeId = $ch; otp = $otp }
Check 'correct OTP verifies (204)' ($r.Code -eq 204) "got $($r.Code) $($r.Text)"

Write-Host "`n[2] Login, JWT, refresh rotation, logout" -ForegroundColor Cyan
$s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
$r = Call POST '/api/auth/login' @{ identifier = $user; password = $newPw } $s
Check 'login OK with access token' ($r.Code -eq 200 -and $r.Json.accessToken -and -not $r.Json.mfaRequired) "got $($r.Code) $($r.Text)"
$tok = $r.Json.accessToken
Check 'refresh token NOT in response body' ($r.Text -notmatch 'refresh')
$cookie = $s.Cookies.GetCookies([uri]"$Base/api/auth/") | ? { $_.Name -eq 'refresh_token' }
Check 'refresh cookie is HttpOnly' ($cookie -and $cookie.HttpOnly)
$r = Call GET '/api/auth/me' $null $null $tok
Check '/me with JWT returns the user' ($r.Code -eq 200 -and $r.Json.username -eq $user)
$r = Call GET '/api/auth/me'
Check '/me without JWT is 401' ($r.Code -eq 401)
$r = Call GET '/api/auth/me' $null $null ($tok.Substring(0, $tok.Length - 4) + 'AAAA')
Check '/me with tampered JWT is 401' ($r.Code -eq 401)
$r = Call POST '/api/auth/refresh' $null $s
Check 'refresh without X-Requested-With blocked (403)' ($r.Code -eq 403)
$old = $cookie.Value
$r = Call POST '/api/auth/refresh' $null $s -Ajax
Check 'refresh rotates token (200 + new access token)' ($r.Code -eq 200 -and $r.Json.accessToken)
$new = ($s.Cookies.GetCookies([uri]"$Base/api/auth/") | ? { $_.Name -eq 'refresh_token' }).Value
Check 'refresh cookie value changed' ($new -ne $old)
$s2 = New-Object Microsoft.PowerShell.Commands.WebRequestSession
$s2.Cookies.Add((New-Object Net.Cookie('refresh_token', $old, '/api/auth', ([uri]$Base).Host)))
$r = Call POST '/api/auth/refresh' $null $s2 -Ajax
Check 'REUSE of old refresh token rejected (401)' ($r.Code -eq 401)
$r = Call POST '/api/auth/refresh' $null $s -Ajax
Check 'reuse detection revoked the whole session (401)' ($r.Code -eq 401)

$s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
$r = Call POST '/api/auth/login' @{ identifier = $email; password = $newPw } $s
$tok = $r.Json.accessToken
$r = Call GET '/api/auth/sessions' $null $null $tok
Check 'sessions list shows active session' ($r.Code -eq 200 -and @($r.Json).Count -ge 1)
$r = Call POST '/api/auth/logout' $null $s -Ajax
Check 'logout returns 204' ($r.Code -eq 204)
$r = Call POST '/api/auth/refresh' $null $s -Ajax
Check 'refresh after logout is 401' ($r.Code -eq 401)

Write-Host "`n[3] Forgot / reset password" -ForegroundColor Cyan
$r = Call POST '/api/auth/forgot-password' @{ email = $email }
Check 'forgot-password returns challenge' ($r.Code -eq 200 -and $r.Json.challengeId)
$ch = $r.Json.challengeId
$r2 = Call POST '/api/auth/forgot-password' @{ email = 'nobody@nowhere.example' }
Check 'unknown email gets same-shaped answer (no enumeration)' ($r2.Code -eq 200 -and $r2.Json.challengeId)
Start-Sleep 1
$otp = MailOtp $email
$resetPw = 'N3wStrongPass'
$r = Call POST '/api/auth/reset-password' @{ challengeId = $ch; otp = $otp; newPassword = $resetPw }
Check 'reset-password with OTP (204)' ($r.Code -eq 204) "got $($r.Code) $($r.Text)"
$r = Call POST '/api/auth/login' @{ identifier = $email; password = $newPw }
Check 'old password no longer works' ($r.Code -eq 401)
$r = Call POST '/api/auth/login' @{ identifier = $email; password = $resetPw }
Check 'new password works' ($r.Code -eq 200)

Write-Host "`n[4] Brute force -> lockout" -ForegroundColor Cyan
$codes = @()
1..6 | % { $codes += (Call POST '/api/auth/login' @{ identifier = $email; password = 'WrongPass1' }).Code }
Check 'wrong passwords give 401 then lockout (423)' ($codes -contains 423) ($codes -join ',')
$r = Call POST '/api/auth/login' @{ identifier = $email; password = $resetPw }
Check 'even the correct password is refused while locked (423)' ($r.Code -eq 423)

Write-Host "`n[5] Admin / Super Admin MFA (TOTP)" -ForegroundColor Cyan
foreach ($acct in 'superadmin', 'admin01') {
    $s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
    $r = Call POST '/api/auth/login' @{ identifier = $acct; password = $pw } $s
    Check "$acct password step asks for MFA" ($r.Code -eq 200 -and $r.Json.mfaRequired -and -not $r.Json.accessToken) "got $($r.Code) $($r.Text)"
    $c = $r.Json.challengeId
    $r = Call POST '/api/auth/mfa/verify' @{ challengeId = $c; code = '000000' } $s
    Check "$acct wrong TOTP rejected (401)" ($r.Code -eq 401)
    $r = Call POST '/api/auth/mfa/verify' @{ challengeId = $c; code = (Totp $totpSecret) } $s
    Check "$acct correct TOTP issues token" ($r.Code -eq 200 -and $r.Json.accessToken -and $r.Json.user.userType -match 'ADMIN') "got $($r.Code) $($r.Text)"
    $r = Call POST '/api/auth/mfa/verify' @{ challengeId = $c; code = (Totp $totpSecret) } $s
    Check "$acct challenge cannot be reused (400)" ($r.Code -eq 400)
}

Write-Host "`n[6] Sample accounts" -ForegroundColor Cyan
foreach ($a in 'abc_electronics', 'rahul_k') {
    $r = Call POST '/api/auth/login' @{ identifier = $a; password = $pw }
    Check "$a can sign in" ($r.Code -eq 200 -and $r.Json.accessToken)
}

Write-Host "`nResult: $script:pass passed, $script:fail failed" -ForegroundColor $(if ($script:fail) { 'Red' } else { 'Green' })
exit $script:fail
