# Seller management + KYC (MinIO) tests over real HTTP (through the Gateway).  Usage: .\scripts\test-seller.ps1
param([string]$Base = 'http://localhost:8090')
. "$PSScriptRoot\lib.ps1"
$pw = $script:Env['SEED_PASSWORD']; $stamp = Get-Date -Format 'HHmmss'
$tmp = Join-Path $env:TEMP "kyc-$stamp"; New-Item -ItemType Directory -Force $tmp | Out-Null
function MakePdf($name, $text) { $p = Join-Path $tmp $name; [IO.File]::WriteAllBytes($p, [Text.Encoding]::ASCII.GetBytes("%PDF-1.4`n1 0 obj<</Type/Catalog>>endobj`n% $text`ntrailer<</Root 1 0 R>>`n%%EOF`n")); $p }
function Upload($token, $type, $file) {
    $out = & curl.exe -s -w "`n%{http_code}" -H "Authorization: Bearer $token" -F "documentType=$type" -F "file=@$file" "$Base/api/seller/kyc/documents"
    $lines = @($out); $code = [int]$lines[-1]; $txt = ($lines[0..($lines.Count - 2)] -join "`n")
    $json = $null; try { $json = $txt | ConvertFrom-Json } catch {}
    [pscustomobject]@{ Code = $code; Json = $json; Text = $txt }
}
function Download($token, $path, $outFile) {
    $code = & curl.exe -s -o $outFile -D "$outFile.hdr" -w "%{http_code}" -H "Authorization: Bearer $token" "$Base$path"
    [pscustomobject]@{ Code = [int]$code; Headers = (Get-Content "$outFile.hdr" -Raw) }
}
function Db($sql) { $env:PGPASSWORD = $script:Env['POSTGRES_PASSWORD']; (& psql -h localhost -U postgres -d admin_management_db -t -A -c $sql).Trim() }

Write-Host "`n[1] Edge protection and seeded sellers" -ForegroundColor Cyan
Check 'anonymous: 401 on seller API' ((Call GET '/api/seller/profile').Code -eq 401)
$cust = LoginToken 'rahul_k' $pw
Check 'customer: 403 on seller API' ((Call GET '/api/seller/profile' $null $null $cust).Code -eq 403)
Check 'customer: 403 on admin seller list' ((Call GET '/api/admin/sellers' $null $null $cust).Code -eq 403)
$abc = LoginToken 'abc_electronics' $pw
$p1 = Call GET '/api/seller/profile' $null $null $abc
Check 'SELL001 (abc_electronics) is APPROVED with 3 verified docs and masked bank' ($p1.Json.profile.sellerCode -eq 'SELL001' -and $p1.Json.profile.status -eq 'APPROVED' -and @($p1.Json.documents | ? { $_.status -eq 'VERIFIED' }).Count -eq 3 -and $p1.Json.bankAccount.accountMasked -eq 'XXXXXX7890') $p1.Text
Check 'responses never expose object keys or full account numbers' ($p1.Text -notmatch 'objectKey|object_key|50100234567890|ciphertext')
$metro = LoginToken 'metro_digital' $pw
Check 'SELL002 (metro_digital) is UNDER_REVIEW' ((Call GET '/api/seller/profile' $null $null $metro).Json.profile.status -eq 'UNDER_REVIEW')
Check 'seller cannot use admin seller list (403)' ((Call GET '/api/admin/sellers' $null $null $abc).Code -eq 403)

Write-Host "`n[2] New seller: profile and KYC upload" -ForegroundColor Cyan
$u = "newsell$stamp"; $email = "$u@mail.example"
$reg = Call POST '/api/auth/register' @{ username = $u; email = $email; password = 'Str0ngPass1'; userType = 'SELLER'; fullName = 'New Seller' }
Check 'seller registration accepted' ($reg.Code -eq 201) $reg.Text
$null = Call POST '/api/auth/verify-otp' @{ challengeId = $reg.Json.challengeId; otp = (MailOtp $email) }
$tok = LoginToken $u 'Str0ngPass1'
Check 'no profile yet -> 404' ((Call GET '/api/seller/profile' $null $null $tok).Code -eq 404)
Check 'business name validated (400)' ((Call POST '/api/seller/profile' @{ businessName = 'x' } $null $tok).Code -eq 400)
$cr = Call POST '/api/seller/profile' @{ businessName = "Fresh Goods $stamp" } $null $tok
Check 'create profile -> 201 DRAFT with SELLnnn code' ($cr.Code -eq 201 -and $cr.Json.status -eq 'DRAFT' -and $cr.Json.sellerCode -match '^SELL\d{3}$') $cr.Text
$sid = $cr.Json.id
Check 'second profile refused (409)' ((Call POST '/api/seller/profile' @{ businessName = 'Again' } $null $tok).Code -eq 409)
$sub = Call POST '/api/seller/kyc/submit' $null $null $tok
Check 'submit with nothing uploaded -> 409 listing what is missing' ($sub.Code -eq 409 -and $sub.Text -match 'PAN' -and $sub.Text -match 'bank')
$pan = MakePdf 'pan.pdf' 'pan'; $gst = MakePdf 'gst.pdf' 'gst'; $addr = MakePdf 'addr.pdf' 'address'
$txt = Join-Path $tmp 'fake.pdf'; [IO.File]::WriteAllText($txt, 'this is plain text, not a pdf')
Check 'unknown document type -> 400' ((Upload $tok 'PASSPORT' $pan).Code -eq 400)
Check 'text file renamed .pdf is refused by content check (400)' ((Upload $tok 'PAN' $txt).Code -eq 400)
$big = Join-Path $tmp 'big.pdf'; $bytes = New-Object byte[] (5MB + 100); [Text.Encoding]::ASCII.GetBytes('%PDF-1.4').CopyTo($bytes, 0); [IO.File]::WriteAllBytes($big, $bytes)
Check 'file over 5 MB refused' ((Upload $tok 'PAN' $big).Code -in 400, 413)
$up1 = Upload $tok 'PAN' $pan
Check 'upload PAN -> 201 PENDING' ($up1.Code -eq 201 -and $up1.Json.status -eq 'PENDING') $up1.Text
Check 'upload GST -> 201' ((Upload $tok 'GST' $gst).Code -eq 201)
Check 'upload ADDRESS_PROOF -> 201' ((Upload $tok 'ADDRESS_PROOF' $addr).Code -eq 201)
$pan2 = MakePdf 'pan2.pdf' 'pan replacement'
$up2 = Upload $tok 'PAN' $pan2
Check 'replacing a document keeps one per type' ($up2.Code -eq 201 -and $up2.Json.id -ne $up1.Json.id -and @((Call GET '/api/seller/profile' $null $null $tok).Json.documents).Count -eq 3)
$out = Join-Path $tmp 'down.pdf'; $dl = Download $tok "/api/seller/kyc/documents/$($up2.Json.id)/file" $out
Check 'own document downloads unchanged from MinIO (PDF, nosniff)' ($dl.Code -eq 200 -and (Get-Content $out -Raw) -match 'pan replacement' -and $dl.Headers -match 'application/pdf' -and $dl.Headers -match 'nosniff')
Check 'bad IFSC -> 400' ((Call PUT '/api/seller/bank-account' @{ accountHolder = 'Fresh Goods'; bankName = 'SBI'; ifsc = 'BAD'; accountNumber = '123456789012' } $null $tok).Code -eq 400)
Check 'short account number -> 400' ((Call PUT '/api/seller/bank-account' @{ accountHolder = 'Fresh Goods'; bankName = 'SBI'; ifsc = 'SBIN0001234'; accountNumber = '123' } $null $tok).Code -eq 400)
$bk = Call PUT '/api/seller/bank-account' @{ accountHolder = 'Fresh Goods'; bankName = 'SBI'; ifsc = 'SBIN0001234'; accountNumber = '998877665544' } $null $tok
Check 'bank saved; only last 4 digits returned' ($bk.Code -eq 200 -and $bk.Json.accountMasked -eq 'XXXXXX5544' -and $bk.Text -notmatch '998877665544') $bk.Text
Check 'account number is encrypted at rest' ((& { $env:PGPASSWORD = $script:Env['POSTGRES_PASSWORD']; (& psql -h localhost -U postgres -d seller_management_db -t -A -c "select account_number_ciphertext from seller_bank_accounts where seller_id='$sid' and status='ACTIVE'") }) -notmatch '998877665544')

Write-Host "`n[3] Isolation between sellers and customers" -ForegroundColor Cyan
Check 'another seller cannot download this seller''s document (404)' ((Download $metro "/api/seller/kyc/documents/$($up2.Json.id)/file" (Join-Path $tmp 'x.bin')).Code -eq 404)
Check 'another seller cannot delete it (404)' ((Call DELETE "/api/seller/kyc/documents/$($up2.Json.id)" $null $null $metro).Code -eq 404)
Check 'customer cannot download it (403)' ((Download $cust "/api/seller/kyc/documents/$($up2.Json.id)/file" (Join-Path $tmp 'y.bin')).Code -eq 403)

Write-Host "`n[4] Submit for review" -ForegroundColor Cyan
$sub = Call POST '/api/seller/kyc/submit' $null $null $tok
Check 'submit -> UNDER_REVIEW' ($sub.Code -eq 200 -and $sub.Json.status -eq 'UNDER_REVIEW') $sub.Text
Check 'documents locked while under review (409)' ((Upload $tok 'GST' $gst).Code -eq 409)
Check 'bank locked while under review (409)' ((Call PUT '/api/seller/bank-account' @{ accountHolder = 'A B'; bankName = 'SBI'; ifsc = 'SBIN0001234'; accountNumber = '123456789012' } $null $tok).Code -eq 409)

Write-Host "`n[5] Admin review" -ForegroundColor Cyan
$adm = MfaToken 'admin01'
$ls = Call GET "/api/admin/sellers?status=UNDER_REVIEW&q=Fresh%20Goods%20$stamp" $null $null $adm
Check 'admin lists the seller under review' ($ls.Code -eq 200 -and $ls.Json.items.Count -eq 1 -and $ls.Json.items[0].id -eq $sid) $ls.Text
$det = Call GET "/api/admin/sellers/$sid" $null $null $adm
Check 'admin detail: email, 3 documents, masked bank, history' ($det.Json.email -eq $email -and $det.Json.kyc.documents.Count -eq 3 -and $det.Json.kyc.bankAccount.accountMasked -eq 'XXXXXX5544' -and $det.Json.kyc.history.Count -ge 2) $det.Text
$doc = $det.Json.kyc.documents | ? { $_.documentType -eq 'PAN' }
$adl = Download $adm "/api/admin/sellers/$sid/documents/$($doc.id)/file" (Join-Path $tmp 'adm.pdf')
Check 'admin downloads the KYC document' ($adl.Code -eq 200 -and $adl.Headers -match 'application/pdf')
Check 'document of another seller is not served under this seller id (404)' ((Download $adm "/api/admin/sellers/$($p1.Json.profile.id)/documents/$($doc.id)/file" (Join-Path $tmp 'z.bin')).Code -eq 404)
Check 'reject without remarks -> 400' ((Call POST "/api/admin/sellers/$sid/decision" @{ decision = 'REJECTED' } $null $adm).Code -eq 400)
Check 'resubmit without selecting documents -> 400' ((Call POST "/api/admin/sellers/$sid/decision" @{ decision = 'RESUBMIT'; remarks = 'Blurry scan' } $null $adm).Code -eq 400)
Check 'unknown decision -> 400' ((Call POST "/api/admin/sellers/$sid/decision" @{ decision = 'MAYBE' } $null $adm).Code -eq 400)
$rs = Call POST "/api/admin/sellers/$sid/decision" @{ decision = 'RESUBMIT'; remarks = 'PAN scan is blurry'; rejectedDocumentIds = @($doc.id) } $null $adm
Check 'resubmit -> RESUBMIT_REQUIRED' ($rs.Code -eq 200 -and $rs.Json.status -eq 'RESUBMIT_REQUIRED') $rs.Text
$mine = Call GET '/api/seller/profile' $null $null $tok
Check 'seller sees PAN REJECTED and the reason in history' (($mine.Json.documents | ? { $_.documentType -eq 'PAN' }).status -eq 'REJECTED' -and ($mine.Json.history.reason -contains 'PAN scan is blurry'))
Check 'submit blocked until the rejected document is replaced (409)' ((Call POST '/api/seller/kyc/submit' $null $null $tok).Code -eq 409)
Check 'seller replaces the rejected PAN' ((Upload $tok 'PAN' (MakePdf 'pan3.pdf' 'pan clear')).Code -eq 201)
Check 'resubmit -> UNDER_REVIEW' ((Call POST '/api/seller/kyc/submit' $null $null $tok).Json.status -eq 'UNDER_REVIEW')
$ap = Call POST "/api/admin/sellers/$sid/decision" @{ decision = 'APPROVED' } $null $adm
Check 'approve -> APPROVED' ($ap.Code -eq 200 -and $ap.Json.status -eq 'APPROVED') $ap.Text
Check 'all documents now VERIFIED' (@((Call GET '/api/seller/profile' $null $null $tok).Json.documents | ? { $_.status -eq 'VERIFIED' }).Count -eq 3)
Check 'deciding twice -> 409' ((Call POST "/api/admin/sellers/$sid/decision" @{ decision = 'APPROVED' } $null $adm).Code -eq 409)
Check 'approved seller cannot edit KYC (409)' ((Upload $tok 'GST' $gst).Code -eq 409)
Check 'decisions recorded in admin_management_db.seller_approvals (RESUBMIT + APPROVED by ADMIN001)' ((Db "select count(*) from seller_approvals sa join admin_profiles ap on ap.id=sa.admin_id where sa.seller_id='$sid' and ap.admin_code='ADMIN001'") -eq '2')

Write-Host "`n[6] Suspend / reactivate" -ForegroundColor Cyan
Check 'suspend needs a reason (400)' ((Call POST "/api/admin/sellers/$sid/active" @{ active = $false } $null $adm).Code -eq 400)
$sp = Call POST "/api/admin/sellers/$sid/active" @{ active = $false; reason = 'Counterfeit complaint' } $null $adm
Check 'suspend -> SUSPENDED' ($sp.Json.status -eq 'SUSPENDED') $sp.Text
Check 'suspend twice -> 409' ((Call POST "/api/admin/sellers/$sid/active" @{ active = $false; reason = 'again' } $null $adm).Code -eq 409)
Check 'reactivate -> APPROVED' ((Call POST "/api/admin/sellers/$sid/active" @{ active = $true; reason = 'Complaint closed' } $null $adm).Json.status -eq 'APPROVED')
Check 'history lists every change with reasons' ((Call GET "/api/admin/sellers/$sid" $null $null $adm).Json.kyc.history.reason -contains 'Counterfeit complaint')
$sup = MfaToken 'superadmin'
Check 'super admin can also view the sellers list' ((Call GET '/api/admin/sellers' $null $null $sup).Code -eq 200)
Check 'stats endpoint counts statuses' ((Call GET '/api/admin/sellers/stats' $null $null $adm).Json.approved -ge 2)

Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
Summary