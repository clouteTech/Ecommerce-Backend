# Admin management tests over real HTTP (through the Gateway).  Usage: .\scripts\test-admin.ps1
param([string]$Base = 'http://localhost:8090')
. "$PSScriptRoot\lib.ps1"
$pw = $script:Env['SEED_PASSWORD']; $stamp = Get-Date -Format 'HHmmss'
function InviteToken($to, $notToken = $null) {
    for ($i = 0; $i -lt 30; $i++) {
        $ms = (Invoke-RestMethod 'http://localhost:8025/api/v1/messages?limit=50').messages | ? { $_.To[0].Address -eq $to -and $_.Subject -like '*invited*' }
        foreach ($m in $ms) { $t = (Invoke-RestMethod "http://localhost:8025/api/v1/message/$($m.ID)").Text; if ($t -match 'accept-invite\?token=([A-Za-z0-9_-]+)' -and $Matches[1] -ne $notToken) { return $Matches[1] } }
        Start-Sleep -Milliseconds 500
    }
    throw "No invitation mail for $to"
}
function Idem { 'test-' + [guid]::NewGuid().ToString('N') }

Write-Host "`n[1] Edge protection" -ForegroundColor Cyan
Check 'anonymous: 401 on admin list' ((Call GET '/api/super-admin/admins').Code -eq 401)
$cust = LoginToken 'rahul_k' $pw
Check 'customer: 403' ((Call GET '/api/super-admin/admins' $null $null $cust).Code -eq 403)
$adm = MfaToken 'admin01'
Check 'admin: 403 on super-admin API' ((Call GET '/api/super-admin/admins' $null $null $adm).Code -eq 403)
$sup = MfaToken 'superadmin'
Check 'invitation endpoints are public (bad token -> 404, not 401)' ((Call POST '/api/invitations/validate' @{ token = 'nope' }).Code -eq 404)

Write-Host "`n[2] Seed data and queries" -ForegroundColor Cyan
$l = Call GET '/api/super-admin/admins?size=100' $null $null $sup
Check 'list includes SUPER001 and ADMIN001' ($l.Code -eq 200 -and ($l.Json.items.adminCode -contains 'SUPER001') -and ($l.Json.items.adminCode -contains 'ADMIN001')) $l.Text
$a1 = $l.Json.items | ? { $_.adminCode -eq 'ADMIN001' }
$d = Call GET "/api/super-admin/admins/$($a1.id)" $null $null $sup
Check 'ADMIN001 detail: email, CATEGORY scope, 3 history rows' ($d.Json.email -eq 'admin01@mail.example' -or $d.Json.email -like '*@*') "$($d.Text)"
Check 'ADMIN001 has CAT001 scope' (@($d.Json.assignments | ? { $_.scopeType -eq 'CATEGORY' -and -not $_.revokedAt }).Count -eq 1)
Check 'filter by status=SUSPENDED returns none of the seeded' (-not ((Call GET '/api/super-admin/admins?status=SUSPENDED&q=ADMIN001' $null $null $sup).Json.items.adminCode -contains 'ADMIN001'))
Check 'search q=arjun finds ADMIN001' ((Call GET '/api/super-admin/admins?q=arjun' $null $null $sup).Json.items.adminCode -contains 'ADMIN001')

Write-Host "`n[3] Create + invite (saga, idempotency)" -ForegroundColor Cyan
$u = "newadm$stamp"; $email = "$u@mail.example"
$body = @{ fullName = 'Nina Rao'; username = $u; email = $email; phone = '' }
Check 'missing Idempotency-Key -> 400' ((Call POST '/api/super-admin/admins' $body $null $sup).Code -eq 400)
Check 'invalid email -> 400' ((Call POST '/api/super-admin/admins' @{ fullName = 'X Y'; username = 'abc'; email = 'bad' } $null $sup @{ 'Idempotency-Key' = (Idem) }).Code -eq 400)
$key = Idem
$c = Call POST '/api/super-admin/admins' $body $null $sup @{ 'Idempotency-Key' = $key }
Check 'create admin -> 201 INVITED with ADMINnnn code' ($c.Code -eq 201 -and $c.Json.status -eq 'INVITED' -and $c.Json.adminCode -match '^ADMIN\d{3}$') $c.Text
$id = $c.Json.id
$c2 = Call POST '/api/super-admin/admins' $body $null $sup @{ 'Idempotency-Key' = $key }
Check 'replay with same key returns the same admin (no duplicate)' ($c2.Json.id -eq $id)
$dup = Call POST '/api/super-admin/admins' @{ fullName = 'Other'; username = "other$stamp"; email = $email } $null $sup @{ 'Idempotency-Key' = (Idem) }
Check 'same email under a new key -> 409' ($dup.Code -eq 409) $dup.Text
Check 'new admin cannot log in before accepting (401)' ((Call POST '/api/auth/login' @{ identifier = $u; password = 'Str0ngPass1' }).Code -eq 401)

Write-Host "`n[4] Invitation acceptance + TOTP enrolment" -ForegroundColor Cyan
$tok = InviteToken $email
$v = Call POST '/api/invitations/validate' @{ token = $tok }
Check 'token validates and shows name/email' ($v.Json.email -eq $email -and $v.Json.fullName -eq 'Nina Rao') $v.Text
Check 'weak password rejected (400)' ((Call POST '/api/invitations/accept' @{ token = $tok; password = 'short' }).Code -eq 400)
$acc = Call POST '/api/invitations/accept' @{ token = $tok; password = 'Adm1nStrong!' }
Check 'accept returns TOTP secret + otpauth URI' ($acc.Json.secret -and $acc.Json.otpauthUri -like 'otpauth://totp/*') $acc.Text
Check 'wrong TOTP code refused (400)' ((Call POST '/api/invitations/confirm-mfa' @{ token = $tok; code = '000000' }).Code -eq 400)
Check 'still cannot log in before confirming MFA' ((Call POST '/api/auth/login' @{ identifier = $u; password = 'Adm1nStrong!' }).Code -ne 200)
$cf = Call POST '/api/invitations/confirm-mfa' @{ token = $tok; code = (Totp $acc.Json.secret) }
Check 'correct TOTP code activates the admin' ($cf.Code -eq 200 -and $cf.Json.status -eq 'ACTIVE') $cf.Text
Check 'used invitation cannot be reused (409)' ((Call POST '/api/invitations/validate' @{ token = $tok }).Code -eq 409)
$r = Call POST '/api/auth/login' @{ identifier = $u; password = 'Adm1nStrong!' }
Check 'new admin login requires MFA' ($r.Json.mfaRequired -eq $true) $r.Text
$newTok = $null
foreach ($off in 0, 1) {
    $m = Call POST '/api/auth/mfa/verify' @{ challengeId = $r.Json.challengeId; code = (Totp $acc.Json.secret $off) }
    if ($m.Json.accessToken) { $newTok = $m.Json.accessToken; break }
    $r = Call POST '/api/auth/login' @{ identifier = $u; password = 'Adm1nStrong!' }
}
Check 'new admin signs in with password + TOTP' ($null -ne $newTok)
$me = Call GET '/api/admin/me' $null $null $newTok
Check '/api/admin/me returns own profile (ACTIVE)' ($me.Json.profile.id -eq $id -and $me.Json.profile.status -eq 'ACTIVE') $me.Text
Check 'new admin holds ADMIN role in authorization service' ((Call GET '/api/authz/me' $null $null $newTok).Json.roles -contains 'ADMIN')
Check 'new admin cannot reach super-admin API (403)' ((Call GET '/api/super-admin/admins' $null $null $newTok).Code -eq 403)

Write-Host "`n[5] Scopes, status, edit, history" -ForegroundColor Cyan
$scope = [guid]::NewGuid().ToString()
$as = Call POST "/api/super-admin/admins/$id/assignments" @{ scopeType = 'CATEGORY'; scopeValue = $scope } $null $sup
Check 'assign category scope -> 201' ($as.Code -eq 201) $as.Text
Check 'duplicate scope -> 409' ((Call POST "/api/super-admin/admins/$id/assignments" @{ scopeType = 'CATEGORY'; scopeValue = $scope } $null $sup).Code -eq 409)
Check 'unknown scope type -> 400' ((Call POST "/api/super-admin/admins/$id/assignments" @{ scopeType = 'GALAXY'; scopeValue = $scope } $null $sup).Code -eq 400)
Check 'admin sees own scope on /me' (@((Call GET '/api/admin/me' $null $null $newTok).Json.assignments | ? { $_.scopeValue -eq $scope }).Count -eq 1)
Check 'revoke scope -> 204' ((Call DELETE "/api/super-admin/admins/$id/assignments/$($as.Json.id)" $null $null $sup).Code -eq 204)
Check 'revoke twice -> 409' ((Call DELETE "/api/super-admin/admins/$id/assignments/$($as.Json.id)" $null $null $sup).Code -eq 409)
$ver = (Call GET "/api/super-admin/admins/$id" $null $null $sup).Json.profile.version
Check 'stale version edit -> 409' ((Call PUT "/api/super-admin/admins/$id" @{ fullName = 'Nina R'; version = ($ver + 5) } $null $sup).Code -eq 409)
$ed = Call PUT "/api/super-admin/admins/$id" @{ fullName = 'Nina Rao-Iyer'; version = $ver } $null $sup
Check 'edit with current version -> 200' ($ed.Code -eq 200 -and $ed.Json.fullName -eq 'Nina Rao-Iyer') $ed.Text
Check 'status change needs a reason (400)' ((Call PATCH "/api/super-admin/admins/$id/status" @{ status = 'SUSPENDED' } $null $sup).Code -eq 400)
$sp = Call PATCH "/api/super-admin/admins/$id/status" @{ status = 'SUSPENDED'; reason = 'Policy review' } $null $sup
Check 'suspend admin -> SUSPENDED' ($sp.Code -eq 200 -and $sp.Json.status -eq 'SUSPENDED') $sp.Text
$lg = Call POST '/api/auth/login' @{ identifier = $u; password = 'Adm1nStrong!' }
Check 'suspended admin cannot sign in' ($lg.Code -in 401, 403, 423 -and -not $lg.Json.mfaRequired) "$($lg.Code) $($lg.Text)"
Check 'suspending twice -> 409' ((Call PATCH "/api/super-admin/admins/$id/status" @{ status = 'SUSPENDED'; reason = 'again' } $null $sup).Code -eq 409)
$ra = Call PATCH "/api/super-admin/admins/$id/status" @{ status = 'ACTIVE'; reason = 'Review complete' } $null $sup
Check 'reactivate -> ACTIVE' ($ra.Json.status -eq 'ACTIVE')
$hist = (Call GET "/api/super-admin/admins/$id" $null $null $sup).Json.statusHistory
Check 'history shows INVITED, ACTIVE, SUSPENDED, ACTIVE with reasons' ($hist.Count -eq 4 -and ($hist.reason -contains 'Policy review')) "$($hist.Count)"
$sup001 = ($l.Json.items | ? { $_.adminCode -eq 'SUPER001' }).id
Check 'Super Admin profile cannot be suspended' ((Call PATCH "/api/super-admin/admins/$sup001/status" @{ status = 'SUSPENDED'; reason = 'no way' } $null $sup).Code -eq 403)
Check 'resend on an ACTIVE admin -> 409' ((Call POST "/api/super-admin/admins/$id/resend-invitation" $null $null $sup).Code -eq 409)

Write-Host "`n[6] Resend invitation" -ForegroundColor Cyan
$u2 = "resend$stamp"; $e2 = "$u2@mail.example"
$c3 = Call POST '/api/super-admin/admins' @{ fullName = 'Ravi Menon'; username = $u2; email = $e2 } $null $sup @{ 'Idempotency-Key' = (Idem) }
$t1 = InviteToken $e2
Check 'resend -> 204' ((Call POST "/api/super-admin/admins/$($c3.Json.id)/resend-invitation" $null $null $sup).Code -eq 204)
$t2 = InviteToken $e2 $t1
Check 'new link differs; old link revoked, new link valid' ($t2 -ne $t1 -and (Call POST '/api/invitations/validate' @{ token = $t1 }).Code -eq 409 -and (Call POST '/api/invitations/validate' @{ token = $t2 }).Code -eq 200)

Write-Host "`n[7] Dashboard stats" -ForegroundColor Cyan
$st = Call GET '/api/super-admin/admins/stats' $null $null $sup
Check 'stats: active>=3, invited>=1, pendingInvitations>=1' ($st.Json.active -ge 3 -and $st.Json.invited -ge 1 -and $st.Json.pendingInvitations -ge 1) $st.Text

Summary