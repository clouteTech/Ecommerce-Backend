# Authorization (RBAC + ABAC) tests over real HTTP.  Usage: .\scripts\test-authz.ps1 [-Base http://localhost:8090]
param([string]$Base = 'http://localhost:8090', [string]$AuthzDirect = 'http://localhost:8102')
. "$PSScriptRoot\lib.ps1"
$pw = $script:Env['SEED_PASSWORD']; $ikey = $script:Env['INTERNAL_API_KEY']
$U = @{ super = '00000000-0000-0000-0000-000000000001'; admin = '00000000-0000-0000-0000-000000000002'; rahul = '00000000-0000-0000-0000-000000000004'; priya = '00000000-0000-0000-0000-000000000005' }
$stamp = Get-Date -Format 'HHmmss'

Write-Host "`n[1] Edge protection (Gateway + service)" -ForegroundColor Cyan
Check 'anonymous cannot list roles (401)' ((Call GET '/api/super-admin/roles').Code -eq 401)
$cust = LoginToken 'rahul_k' $pw
Check 'customer token refused on super-admin API (403 at gateway)' ((Call GET '/api/super-admin/roles' $null $null $cust).Code -eq 403)
$adm = MfaToken 'admin01'
Check 'admin token refused on super-admin API (403)' ((Call GET '/api/super-admin/roles' $null $null $adm).Code -eq 403)
$sup = MfaToken 'superadmin'
Check '/api/internal is not routed through the gateway' ((Call POST '/api/internal/authz/check' @{}).Code -in 401, 404)

Write-Host "`n[2] Catalogue reads" -ForegroundColor Cyan
$roles = Call GET '/api/super-admin/roles' $null $null $sup
Check 'super admin lists 4 system roles' ($roles.Code -eq 200 -and @($roles.Json | ? { $_.system }).Count -eq 4) "$($roles.Code)"
$sa = $roles.Json | ? { $_.code -eq 'SUPER_ADMIN' }; $ad = $roles.Json | ? { $_.code -eq 'ADMIN' }
$perms0 = Call GET '/api/super-admin/permissions' $null $null $sup
Check 'SUPER_ADMIN holds every permission in the catalogue' ($sa.permissions.Count -eq @($perms0.Json).Count -and $sa.permissions.Count -ge 26) "$($sa.permissions.Count) vs $(@($perms0.Json).Count)"
Check 'ADMIN does not hold super-admin-only permissions' (-not ($ad.permissions -contains 'CREATE_ADMIN') -and ($ad.permissions -contains 'APPROVE_SELLER_KYC'))
$perms = Call GET '/api/super-admin/permissions' $null $null $sup
Check 'permission catalogue has at least the 26 seeded entries' (@($perms.Json).Count -ge 26)
Check 'seeded ABAC policies exist (2)' (@((Call GET '/api/super-admin/policies' $null $null $sup).Json).Count -ge 2)

Write-Host "`n[3] My access (drives the UI)" -ForegroundColor Cyan
$me = Call GET '/api/authz/me' $null $null $sup
Check 'super admin: role SUPER_ADMIN + all permissions' ($me.Json.roles -contains 'SUPER_ADMIN' -and $me.Json.permissions.Count -ge 26)
$me = Call GET '/api/authz/me' $null $null $cust
Check 'customer can PLACE_ORDER but not APPROVE_SELLER_KYC' (($me.Json.permissions -contains 'PLACE_ORDER') -and -not ($me.Json.permissions -contains 'APPROVE_SELLER_KYC'))
$n = "lazy$stamp"
$reg = Call POST '/api/auth/register' @{ username = $n; email = "$n@mail.example"; password = 'Str0ngPass1'; userType = 'CUSTOMER'; fullName = 'Lazy Role' }
$null = Call POST '/api/auth/verify-otp' @{ challengeId = $reg.Json.challengeId; otp = (MailOtp "$n@mail.example") }
$newTok = LoginToken $n 'Str0ngPass1'
$me = Call GET '/api/authz/me' $null $null $newTok
Check 'brand-new customer automatically receives the CUSTOMER role' ($me.Json.roles -contains 'CUSTOMER' -and $me.Json.permissions -contains 'WRITE_REVIEW') "$($me.Text)"
Check '/api/authz/me needs a token (401)' ((Call GET '/api/authz/me').Code -eq 401)

Write-Host "`n[4] Role management" -ForegroundColor Cyan
$code = "QA_LEAD_$stamp"
$r = Call POST '/api/super-admin/roles' @{ code = $code; name = 'QA Lead' } $null $sup
Check 'create role (201)' ($r.Code -eq 201 -and -not $r.Json.system) "$($r.Code) $($r.Text)"; $rid = $r.Json.id
Check 'duplicate role code (409)' ((Call POST '/api/super-admin/roles' @{ code = $code; name = 'x' } $null $sup).Code -eq 409)
Check 'bad role code rejected (400)' ((Call POST '/api/super-admin/roles' @{ code = 'bad code'; name = 'x' } $null $sup).Code -eq 400)
$r = Call PUT "/api/super-admin/roles/$rid/permissions" @{ permissionCodes = @('VIEW_REPORTS', 'VIEW_ORDERS') } $null $sup
Check 'set role permissions' ($r.Code -eq 200 -and $r.Json.permissions.Count -eq 2) "$($r.Code) $($r.Text)"
Check 'super-admin-only permission cannot be granted to a custom role (400)' ((Call PUT "/api/super-admin/roles/$rid/permissions" @{ permissionCodes = @('CREATE_ADMIN') } $null $sup).Code -eq 400)
Check 'unknown permission rejected (400)' ((Call PUT "/api/super-admin/roles/$rid/permissions" @{ permissionCodes = @('NOPE') } $null $sup).Code -eq 400)
Check 'SUPER_ADMIN role is locked (403)' ((Call PUT "/api/super-admin/roles/$($sa.id)/permissions" @{ permissionCodes = @('VIEW_REPORTS') } $null $sup).Code -eq 403)
Check 'rename role' ((Call PUT "/api/super-admin/roles/$rid" @{ name = 'QA Lead (renamed)'; status = 'ACTIVE' } $null $sup).Json.name -eq 'QA Lead (renamed)')
Check 'system role cannot be deleted (403)' ((Call DELETE "/api/super-admin/roles/$($ad.id)" $null $null $sup).Code -eq 403)
$pc = "TEST_PERM_$stamp"
$r = Call POST '/api/super-admin/permissions' @{ code = $pc; description = 'test permission'; superAdminOnly = $false } $null $sup
Check 'create permission (201)' ($r.Code -eq 201) "$($r.Code) $($r.Text)"
Check 'new permission is auto-granted to SUPER_ADMIN' ((Call GET '/api/authz/me' $null $null $sup).Json.permissions -contains $pc)
Check 'duplicate permission (409)' ((Call POST '/api/super-admin/permissions' @{ code = $pc; description = 'x'; superAdminOnly = $false } $null $sup).Code -eq 409)

Write-Host "`n[5] Role assignment rules" -ForegroundColor Cyan
$r = Call POST '/api/super-admin/role-assignments' @{ userId = $U.priya; roleId = $rid } $null $sup
Check 'assign role to a user (201)' ($r.Code -eq 201 -and $r.Json.roleCode -eq $code -and $r.Json.assignedBy -eq $U.super) "$($r.Code) $($r.Text)"; $aid = $r.Json.id
Check 'duplicate active assignment (409)' ((Call POST '/api/super-admin/role-assignments' @{ userId = $U.priya; roleId = $rid } $null $sup).Code -eq 409)
Check 'nobody assigns a role to themselves (403)' ((Call POST '/api/super-admin/role-assignments' @{ userId = $U.super; roleId = $rid } $null $sup).Code -eq 403)
Check 'SUPER_ADMIN role cannot be assigned (403)' ((Call POST '/api/super-admin/role-assignments' @{ userId = $U.priya; roleId = $sa.id } $null $sup).Code -eq 403)
$priya = LoginToken 'priya_n' $pw
$me = Call GET '/api/authz/me' $null $null $priya
Check 'user immediately gains the role permissions' ($me.Json.roles -contains $code -and $me.Json.permissions -contains 'VIEW_REPORTS')
Check 'role cannot be deactivated while assigned (409)' ((Call DELETE "/api/super-admin/roles/$rid" $null $null $sup).Code -eq 409)
Check 'revoke assignment (204)' ((Call DELETE "/api/super-admin/role-assignments/$aid" $null $null $sup).Code -eq 204)
Check 'revoking twice (409)' ((Call DELETE "/api/super-admin/role-assignments/$aid" $null $null $sup).Code -eq 409)
$me = Call GET '/api/authz/me' $null $null $priya
Check 'permissions removed after revoke' (-not ($me.Json.roles -contains $code))
Check 'unused custom role can be deactivated (204)' ((Call DELETE "/api/super-admin/roles/$rid" $null $null $sup).Code -eq 204)
$list = Call GET "/api/super-admin/role-assignments?userId=$($U.priya)&activeOnly=false" $null $null $sup
Check 'assignment history keeps the revoked row' ($list.Json.total -ge 2 -and @($list.Json.items | ? { $_.revokedAt }).Count -ge 1)

Write-Host "`n[6] ABAC policies + decision API" -ForegroundColor Cyan
$H = @{ 'X-Internal-Key' = $ikey }
function Check-Perm($user, $type, $perm, $ctx) { (Call POST '/api/internal/authz/check' @{ userId = $user; userType = $type; permission = $perm; context = $ctx } $null $null $H).Json }
$AB = $AuthzDirect; $saveBase = $Base; $Base = $AB
Check 'decision API refuses calls without the internal key (401)' ((Call POST '/api/internal/authz/check' @{ userId = $U.admin; permission = 'VIEW_ORDERS' }).Code -eq 401)
Check 'decision API refuses a wrong key (401)' ((Call POST '/api/internal/authz/check' @{ userId = $U.admin; permission = 'VIEW_ORDERS' } $null $null @{ 'X-Internal-Key' = 'wrong' }).Code -eq 401)
$d = Check-Perm $U.admin 'ADMIN' 'MANAGE_USERS' @{ 'target.userType' = 'CUSTOMER' }
Check 'ABAC: admin may manage a CUSTOMER' ($d.allowed) ($d | ConvertTo-Json -Compress)
$d = Check-Perm $U.admin 'ADMIN' 'MANAGE_USERS' @{ 'target.userType' = 'ADMIN' }
Check 'ABAC: admin may NOT manage another ADMIN' (-not $d.allowed -and $d.reason -eq 'POLICY_RESTRICTION')
$d = Check-Perm $U.super 'SUPER_ADMIN' 'MANAGE_USERS' @{ 'target.userType' = 'ADMIN' }
Check 'ABAC: admin-only policy does not restrict the super admin' ($d.allowed)
$d = Check-Perm $U.admin 'ADMIN' 'VIEW_ORDERS' @{ 'request.method' = 'GET' }
Check 'ABAC: admin can GET orders' ($d.allowed)
$d = Check-Perm $U.admin 'ADMIN' 'VIEW_ORDERS' @{ 'request.method' = 'DELETE' }
Check 'ABAC: admin cannot modify orders' (-not $d.allowed)
$d = Check-Perm $U.rahul 'CUSTOMER' 'APPROVE_SELLER_KYC' @{}
Check 'RBAC: customer lacks APPROVE_SELLER_KYC' (-not $d.allowed -and $d.reason -eq 'NOT_GRANTED')
$d = Check-Perm $U.admin 'ADMIN' 'CREATE_ADMIN' @{}
Check 'RBAC: admin cannot CREATE_ADMIN' (-not $d.allowed)
$Base = $saveBase

$pcode = "ADMIN_NO_BIG_REFUND_$stamp"
$r = Call POST '/api/super-admin/policies' @{ code = $pcode; permissionCode = 'MANAGE_REFUNDS'; effect = 'DENY'; condition = @{ 'subject.userType' = 'ADMIN'; amount = @{ gte = 100000 } }; priority = 200 } $null $sup
Check 'create DENY policy (201)' ($r.Code -eq 201) "$($r.Code) $($r.Text)"; $polId = $r.Json.id
Check 'invalid policy effect (400)' ((Call POST '/api/super-admin/policies' @{ code = "X_POLICY_$stamp"; permissionCode = 'MANAGE_REFUNDS'; effect = 'MAYBE'; condition = @{ a = 1 }; priority = 1 } $null $sup).Code -eq 400)
$Base = $AB
$d = Check-Perm $U.admin 'ADMIN' 'MANAGE_REFUNDS' @{ amount = 150000 }
Check 'new policy takes effect at once: big refund denied' (-not $d.allowed -and $d.policy -eq $pcode) ($d | ConvertTo-Json -Compress)
$d = Check-Perm $U.admin 'ADMIN' 'MANAGE_REFUNDS' @{ amount = 500 }
Check 'small refund still allowed' ($d.allowed)
$Base = $saveBase
$r = Call PUT "/api/super-admin/policies/$polId" @{ effect = 'DENY'; condition = @{ 'subject.userType' = 'ADMIN'; amount = @{ gte = 100000 } }; priority = 200; status = 'INACTIVE' } $null $sup
Check 'deactivate policy bumps version' ($r.Code -eq 200 -and $r.Json.version -eq 2 -and $r.Json.status -eq 'INACTIVE')
$Base = $AB
$d = Check-Perm $U.admin 'ADMIN' 'MANAGE_REFUNDS' @{ amount = 150000 }
Check 'inactive policy no longer applies' ($d.allowed)
$Base = $saveBase

Write-Host "`n[7] Audit trail" -ForegroundColor Cyan
$a = Call GET '/api/super-admin/permission-audit?size=100' $null $null $sup
$types = @($a.Json.items | % { $_.changeType })
Check 'audit lists role/assignment/policy changes' (($types -contains 'ROLE_CREATED') -and ($types -contains 'ROLE_ASSIGNED') -and ($types -contains 'ROLE_REVOKED') -and ($types -contains 'POLICY_CREATED') -and ($types -contains 'POLICY_UPDATED')) ($types -join ',')
Check 'audit records the acting super admin' (@($a.Json.items | ? { $_.actorUserId -ne $U.super }).Count -eq 0)

Summary