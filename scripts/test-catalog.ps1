# Product catalogue (MongoDB + MinIO) tests over real HTTP through the Gateway.  Usage: .\scripts\test-catalog.ps1
param([string]$Base = 'http://localhost:8090')
. "$PSScriptRoot\lib.ps1"
Add-Type -AssemblyName System.Drawing
$pw = $script:Env['SEED_PASSWORD']; $stamp = Get-Date -Format 'HHmmss'
$tmp = Join-Path $env:TEMP "cat-$stamp"; New-Item -ItemType Directory -Force $tmp | Out-Null
function MakePng($name, $color) { $p = Join-Path $tmp $name; $b = New-Object Drawing.Bitmap 120, 120; $g = [Drawing.Graphics]::FromImage($b); $g.Clear([Drawing.Color]::FromName($color)); $g.Dispose(); $b.Save($p, [Drawing.Imaging.ImageFormat]::Png); $b.Dispose(); $p }
function Upload($token, $prod, $file) {
    $out = & curl.exe -s -w "`n%{http_code}" -H "Authorization: Bearer $token" -F "file=@$file" "$Base/api/seller/products/$prod/images"
    $lines = @($out); $code = [int]$lines[-1]; $txt = ($lines[0..($lines.Count - 2)] -join "`n"); $json = $null; try { $json = $txt | ConvertFrom-Json } catch {}
    [pscustomobject]@{ Code = $code; Json = $json; Text = $txt }
}
function Head($path, $token = $null) {
    $a = @('-s', '-o', 'NUL', '-D', '-', '-w', 'CODE:%{http_code}'); if ($token) { $a += @('-H', "Authorization: Bearer $token") }; $out = & curl.exe @a "$Base$path"; ($out -join "`n")
}
function Mongo($js) { $env:MONGO_JS = $js; & node -e "const {MongoClient}=require('mongodb');" 2>$null | Out-Null }
function Db($sql) { $env:PGPASSWORD = $script:Env['POSTGRES_PASSWORD']; (& psql -h localhost -U postgres -d admin_management_db -t -A -c $sql).Trim() }

Write-Host "`n[1] Guest browsing (no login)" -ForegroundColor Cyan
$cats = Call GET '/api/catalog/categories'
Check 'categories are public: 5 seeded' ($cats.Code -eq 200 -and @($cats.Json).Count -ge 5) $cats.Text
$elec = $cats.Json | ? { $_.name -eq 'Electronics' }
$list = Call GET '/api/catalog/products?size=50'
Check 'public listing shows only PUBLISHED products (no pending/draft)' ($list.Code -eq 200 -and @($list.Json.items).Count -ge 5 -and @($list.Json.items | ? { $_.status -ne 'PUBLISHED' }).Count -eq 0 -and -not ($list.Json.items.title -contains 'Nova Lite Smartphone')) $list.Text
$ecat = Call GET "/api/catalog/products?categoryId=$($elec.id)&size=50"
Check 'category filter includes subcategories (Mobiles, Laptops)' (($ecat.Json.items.title -contains 'Nova X Smartphone') -and ($ecat.Json.items.title -contains 'AeroBook Pro 15 Laptop') -and -not ($ecat.Json.items.title -contains 'Classic Cotton T-Shirt'))
Check 'text search finds the laptop' ((Call GET '/api/catalog/products?q=laptop').Json.items.title -contains 'AeroBook Pro 15 Laptop')
Check 'search escapes regex characters (no error, no match)' ((Call GET '/api/catalog/products?q=.*(').Json.total -eq 0)
$asc = Call GET '/api/catalog/products?sort=price_asc&size=50'; $prices = @($asc.Json.items | % { [decimal]$_.minPrice })
Check 'sort price_asc is ascending' ((($prices | Sort-Object) -join ',') -eq ($prices -join ','))
Check 'sort price_desc starts with the dearest' ([decimal](Call GET '/api/catalog/products?sort=price_desc').Json.items[0].minPrice -ge 58999)
$rng = Call GET '/api/catalog/products?minPrice=2000&maxPrice=3000'
Check 'price range filter (2000-3000) returns only earbuds' ($rng.Json.total -eq 1 -and $rng.Json.items[0].title -like 'PulseBuds*')
Check 'pagination: size 2 -> 2 items, several pages' ((Call GET '/api/catalog/products?size=2').Json.items.Count -eq 2 -and (Call GET '/api/catalog/products?size=2').Json.totalPages -ge 3)
Check 'brand filter works' ((Call GET '/api/catalog/products?brand=nova').Json.total -eq 1)
$phone = ($list.Json.items | ? { $_.title -eq 'Nova X Smartphone' })
$det = Call GET "/api/catalog/products/$($phone.id)"
Check 'detail: variants with prices, images, category, specifications, SEO' ($det.Json.variants.Count -eq 2 -and $det.Json.variants[0].offer.price -gt 0 -and $det.Json.images.Count -ge 1 -and $det.Json.category.name -eq 'Mobiles' -and $det.Json.product.specifications.Count -ge 1 -and $det.Json.product.seo.slug) $det.Text
Check 'detail hides moderation history/remarks from the public' (@($det.Json.product.history).Count -eq 0 -and -not $det.Json.product.moderationRemarks)
Check 'prices are exact decimals (24999.00 as number)' ((($det.Json.variants.offer.price) -contains 24999) -or (($det.Json.variants.offer.price) -contains 24999.0))
$img = $det.Json.images[0]; $h = Head "/api/catalog/products/$($phone.id)/images/$($img.id)/file"
Check 'public image served from MinIO as PNG with nosniff and caching' ($h -match 'CODE:200' -and $h -match 'image/png' -and $h -match 'nosniff' -and $h -match 'max-age')
$pend = Call GET '/api/catalog/products?size=50'
$sup = MfaToken 'superadmin'; $adm = MfaToken 'admin01'
$pendList = Call GET '/api/admin/products?status=PENDING_APPROVAL' $null $null $adm
$nl = $pendList.Json.items | ? { $_.title -eq 'Nova Lite Smartphone' }
Check 'unpublished product is not visible to guests (404)' ((Call GET "/api/catalog/products/$($nl.id)").Code -eq 404)
Check 'unpublished product image is not public (404)' ((Head "/api/catalog/products/$($nl.id)/images/anything/file") -match 'CODE:404')
Check 'category attributes are inherited and public' (@((Call GET "/api/catalog/categories/$(($cats.Json | ? { $_.name -eq 'Mobiles' }).id)/attributes").Json | % { $_.name }) -contains 'Warranty')

Write-Host "`n[2] Access control" -ForegroundColor Cyan
Check 'anonymous: 401 on seller products' ((Call GET '/api/seller/products').Code -eq 401)
$cust = LoginToken 'rahul_k' $pw
Check 'customer: 403 on seller products' ((Call GET '/api/seller/products' $null $null $cust).Code -eq 403)
Check 'customer: 403 on admin products' ((Call GET '/api/admin/products' $null $null $cust).Code -eq 403)
$abc = LoginToken 'abc_electronics' $pw; $metro = LoginToken 'metro_digital' $pw
Check 'seller: 403 on admin products' ((Call GET '/api/admin/products' $null $null $abc).Code -eq 403)
Check 'unapproved seller (SELL002) cannot create products' ((Call POST '/api/seller/products' @{ title = 'Blocked product'; description = 'x'; categoryId = $elec.id } $null $metro).Code -eq 403)

Write-Host "`n[3] Seller creates a product" -ForegroundColor Cyan
$mob = $cats.Json | ? { $_.name -eq 'Mobiles' }
Check 'validation: short title -> 400' ((Call POST '/api/seller/products' @{ title = 'ab'; categoryId = $mob.id } $null $abc).Code -eq 400)
Check 'unknown category -> 400' ((Call POST '/api/seller/products' @{ title = "Phone $stamp"; categoryId = 'nope' } $null $abc).Code -eq 400)
Check 'enum attribute outside allowed options -> 400' ((Call POST '/api/seller/products' @{ title = "Phone $stamp"; categoryId = $mob.id; attributes = @{ Storage = '1 TB' } } $null $abc).Code -eq 400)
Check 'unknown attribute -> 400' ((Call POST '/api/seller/products' @{ title = "Phone $stamp"; categoryId = $mob.id; attributes = @{ Colour = 'x' } } $null $abc).Code -eq 400)
$body = @{ title = "Test Phone $stamp"; description = 'A thoroughly tested phone with a bright display and a long lasting battery.'; categoryId = $mob.id; brand = 'TestCo'
    specifications = @(@{ name = 'Display'; value = '6 inch' }); attributes = @{ Storage = '128 GB' }; metaTitle = 'Test Phone'; metaDescription = 'Great test phone' }
$c = Call POST '/api/seller/products' $body $null $abc
Check 'create product -> 201 DRAFT owned by SELL001' ($c.Code -eq 201 -and $c.Json.status -eq 'DRAFT' -and $c.Json.sellerId -eq '00000000-0000-0000-0011-000000000001' -and $c.Json.seo.slug -match '^test-phone') $c.Text
$prod = $c.Json.id
Check 'draft is invisible to guests (404)' ((Call GET "/api/catalog/products/$prod").Code -eq 404)
Check 'draft is invisible to admins (404)' ((Call GET "/api/admin/products/$prod" $null $null $adm).Code -eq 404)
Check 'another seller cannot see it (404)' ((Call GET "/api/seller/products/$prod" $null $null $metro).Code -eq 404)
$sku = "TP-$stamp-A"
$v1 = Call POST "/api/seller/products/$prod/variants" @{ sku = $sku.ToLower(); attributes = @{ Color = 'Black' } } $null $abc
Check 'add variant (SKU upper-cased) -> 201' ($v1.Code -eq 201 -and $v1.Json.sku -eq $sku) $v1.Text
Check 'duplicate SKU -> 409' ((Call POST "/api/seller/products/$prod/variants" @{ sku = $sku } $null $abc).Code -eq 409)
Check 'invalid SKU -> 400' ((Call POST "/api/seller/products/$prod/variants" @{ sku = 'a b' } $null $abc).Code -eq 400)
$v2 = Call POST "/api/seller/products/$prod/variants" @{ sku = "TP-$stamp-B"; attributes = @{ Color = 'Blue' } } $null $abc
Check 'bad prices rejected (0, negative, 3 decimals)' ((Call PUT "/api/seller/products/$prod/variants/$($v1.Json.id)/price" @{ price = 0 } $null $abc).Code -eq 400 -and (Call PUT "/api/seller/products/$prod/variants/$($v1.Json.id)/price" @{ price = -5 } $null $abc).Code -eq 400 -and (Call PUT "/api/seller/products/$prod/variants/$($v1.Json.id)/price" @{ price = 10.123 } $null $abc).Code -eq 400)
$sub = Call POST "/api/seller/products/$prod/submit" $null $null $abc
Check 'submit incomplete -> 409 listing what is missing' ($sub.Code -eq 409 -and $sub.Text -match 'price for every variant' -and $sub.Text -match 'at least one image') $sub.Text
Check 'set price on variant 1' ((Call PUT "/api/seller/products/$prod/variants/$($v1.Json.id)/price" @{ price = 15999.50 } $null $abc).Code -eq 200)
$p2 = Call PUT "/api/seller/products/$prod/variants/$($v2.Json.id)/price" @{ price = 14999 } $null $abc
Check 'set price on variant 2; product minPrice becomes 14999' ($p2.Code -eq 200 -and (Call GET "/api/seller/products/$prod" $null $null $abc).Json.product.minPrice -eq 14999)
Check 'another seller cannot price it (404)' ((Call PUT "/api/seller/products/$prod/variants/$($v1.Json.id)/price" @{ price = 1 } $null $metro).Code -eq 404)

Write-Host "`n[4] Images (MinIO)" -ForegroundColor Cyan
$txt = Join-Path $tmp 'fake.png'; [IO.File]::WriteAllText($txt, 'not an image')
Check 'text renamed .png refused (400)' ((Upload $abc $prod $txt).Code -eq 400)
$big = Join-Path $tmp 'big.png'; $bytes = New-Object byte[] (5MB + 100); [byte[]]$sig = 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A; $sig.CopyTo($bytes, 0); [IO.File]::WriteAllBytes($big, $bytes)
Check 'image over 5 MB refused' ((Upload $abc $prod $big).Code -in 400, 413)
$i1 = Upload $abc $prod (MakePng 'a.png' 'Red')
Check 'first image upload -> 201 and becomes primary' ($i1.Code -eq 201 -and $i1.Json.primary -eq $true) $i1.Text
$i2 = Upload $abc $prod (MakePng 'b.png' 'Blue')
Check 'second image is not primary' ($i2.Code -eq 201 -and $i2.Json.primary -eq $false)
Check 'choose another primary image' ((Call PUT "/api/seller/products/$prod/images/$($i2.Json.id)/primary" $null $null $abc).Code -eq 204 -and ((Call GET "/api/seller/products/$prod" $null $null $abc).Json.images | ? { $_.primary }).id -eq $i2.Json.id)
Check 'owner views the private image (200, no-store)' ((Head "/api/seller/products/$prod/images/$($i1.Json.id)/file" $abc) -match 'CODE:200' -and (Head "/api/seller/products/$prod/images/$($i1.Json.id)/file" $abc) -match 'no-store')
Check 'other seller cannot read the image (404)' ((Head "/api/seller/products/$prod/images/$($i1.Json.id)/file" $metro) -match 'CODE:404')
Check 'deleting the primary image promotes the next one' ((Call DELETE "/api/seller/products/$prod/images/$($i2.Json.id)" $null $null $abc).Code -eq 204 -and ((Call GET "/api/seller/products/$prod" $null $null $abc).Json.images | ? { $_.primary }).id -eq $i1.Json.id)
Check 'a second image can be added again' ((Upload $abc $prod (MakePng 'c.png' 'Green')).Code -eq 201)

Write-Host "`n[5] Submit and moderation" -ForegroundColor Cyan
$sub = Call POST "/api/seller/products/$prod/submit" $null $null $abc
Check 'submit -> PENDING_APPROVAL' ($sub.Code -eq 200 -and $sub.Json.status -eq 'PENDING_APPROVAL') $sub.Text
Check 'content is locked while pending (409)' ((Call PUT "/api/seller/products/$prod" $body $null $abc).Code -eq 409)
Check 'images are locked while pending (409)' ((Upload $abc $prod (MakePng 'd.png' 'Red')).Code -eq 409)
Check 'but price can still be changed' ((Call PUT "/api/seller/products/$prod/variants/$($v1.Json.id)/price" @{ price = 16499 } $null $abc).Code -eq 200)
$q = Call GET "/api/admin/products?status=PENDING_APPROVAL&q=Test%20Phone%20$stamp" $null $null $adm
Check 'admin sees it in the approval queue' ($q.Code -eq 200 -and $q.Json.items.Count -eq 1)
$ad = Call GET "/api/admin/products/$prod" $null $null $adm
Check 'admin review shows history, variants and images' ($ad.Json.product.history.Count -ge 2 -and $ad.Json.variants.Count -eq 2 -and $ad.Json.images.Count -eq 2)
Check 'admin can view the pending image' ((Head "/api/admin/products/$prod/images/$($i1.Json.id)/file" $adm) -match 'CODE:200')
Check 'invalid decision -> 400' ((Call POST "/api/admin/products/$prod/decision" @{ decision = 'MAYBE' } $null $adm).Code -eq 400)
Check 'request changes without remarks -> 400' ((Call POST "/api/admin/products/$prod/decision" @{ decision = 'CHANGES_REQUESTED' } $null $adm).Code -eq 400)
$rc = Call POST "/api/admin/products/$prod/decision" @{ decision = 'CHANGES_REQUESTED'; remarks = 'Add the warranty details' } $null $adm
Check 'request changes -> CHANGES_REQUESTED with remarks' ($rc.Json.status -eq 'CHANGES_REQUESTED' -and $rc.Json.moderationRemarks -eq 'Add the warranty details')
Check 'deciding again -> 409' ((Call POST "/api/admin/products/$prod/decision" @{ decision = 'APPROVED' } $null $adm).Code -eq 409)
$body2 = $body.Clone(); $body2.attributes = @{ Storage = '128 GB' }; $body2.description = 'A thoroughly tested phone with a bright display, a long lasting battery and a one year warranty.'
Check 'seller edits and resubmits' ((Call PUT "/api/seller/products/$prod" $body2 $null $abc).Code -eq 200 -and (Call POST "/api/seller/products/$prod/submit" $null $null $abc).Json.status -eq 'PENDING_APPROVAL')
Check 'cannot publish before approval (409)' ((Call POST "/api/seller/products/$prod/publish" $null $null $abc).Code -eq 409)
$ap = Call POST "/api/admin/products/$prod/decision" @{ decision = 'APPROVED' } $null $adm
Check 'approve -> APPROVED' ($ap.Json.status -eq 'APPROVED') $ap.Text
Check 'approved but not yet published: still invisible to guests' ((Call GET "/api/catalog/products/$prod").Code -eq 404)
Check 'moderation decisions mirrored to admin_management_db.product_moderation (CHANGES_REQUESTED->PENDING row + APPROVED row)' ((Db "select count(*) from product_moderation where product_id='$prod'") -eq '2')
$pb = Call POST "/api/seller/products/$prod/publish" $null $null $abc
Check 'seller publishes -> PUBLISHED' ($pb.Json.status -eq 'PUBLISHED') $pb.Text
$pub = Call GET "/api/catalog/products/$prod"
Check 'guest can now see the product with both variants' ($pub.Code -eq 200 -and $pub.Json.variants.Count -eq 2)
Check 'it appears in the public listing and search' ((Call GET "/api/catalog/products?q=Test%20Phone%20$stamp").Json.total -eq 1)
Check 'admin takedown needs a reason (400)' ((Call POST "/api/admin/products/$prod/live" @{ live = $false } $null $adm).Code -eq 400)
Check 'admin takes the product down' ((Call POST "/api/admin/products/$prod/live" @{ live = $false; reason = 'Safety review' } $null $adm).Json.status -eq 'APPROVED' -and (Call GET "/api/catalog/products/$prod").Code -eq 404)
Check 'admin restores it' ((Call POST "/api/admin/products/$prod/live" @{ live = $true; reason = 'Review passed' } $null $adm).Json.status -eq 'PUBLISHED')
$full = Call GET "/api/admin/products/$prod" $null $null $sup
Check 'super admin audit: full status history with reasons' (($full.Json.product.history.reason -join '|') -match 'Safety review' -and ($full.Json.product.history.reason -join '|') -match 'Add the warranty details')
Check 'seller unpublishes then archives' ((Call POST "/api/seller/products/$prod/unpublish" $null $null $abc).Json.status -eq 'APPROVED' -and (Call POST "/api/seller/products/$prod/archive" $null $null $abc).Json.status -eq 'ARCHIVED')
Check 'archived product is gone from public browse' ((Call GET "/api/catalog/products?q=Test%20Phone%20$stamp").Json.total -eq 0)
Check 'seller dashboard stats count statuses' ((Call GET '/api/seller/products/stats' $null $null $abc).Json.published -ge 5)
Check 'seller list filters by status' ((Call GET '/api/seller/products?status=ARCHIVED' $null $null $abc).Json.items.title -contains "Test Phone $stamp")
Check 'admin stats' ((Call GET '/api/admin/products/stats' $null $null $adm).Json.published -ge 5)

Write-Host "`n[6] Categories and attributes (admin)" -ForegroundColor Cyan
Check 'seller cannot create categories (403)' ((Call POST '/api/admin/categories' @{ name = 'Hack' } $null $abc).Code -eq 403)
$nc = Call POST '/api/admin/categories' @{ name = "Books $stamp" } $null $adm
Check 'create category -> 201 with slug' ($nc.Code -eq 201 -and $nc.Json.slug -eq "books-$stamp") $nc.Text
Check 'duplicate category -> 409' ((Call POST '/api/admin/categories' @{ name = "Books $stamp" } $null $adm).Code -eq 409)
$sc = Call POST '/api/admin/categories' @{ name = "Fiction $stamp"; parentId = $nc.Json.id } $null $adm
Check 'create subcategory' ($sc.Code -eq 201 -and $sc.Json.parentId -eq $nc.Json.id)
Check 'unknown parent -> 400' ((Call POST '/api/admin/categories' @{ name = "Orphan $stamp"; parentId = 'zzz' } $null $adm).Code -eq 400)
$at = Call POST '/api/admin/attributes' @{ categoryId = $nc.Json.id; name = 'Format'; valueType = 'ENUM'; options = @('Hardcover', 'Paperback'); required = $true; filterable = $true } $null $adm
Check 'create ENUM attribute' ($at.Code -eq 201) $at.Text
Check 'ENUM attribute needs 2+ options (400)' ((Call POST '/api/admin/attributes' @{ categoryId = $nc.Json.id; name = 'Bad'; valueType = 'ENUM'; options = @('x') } $null $adm).Code -eq 400)
Check 'duplicate attribute -> 409' ((Call POST '/api/admin/attributes' @{ categoryId = $nc.Json.id; name = 'Format'; valueType = 'TEXT' } $null $adm).Code -eq 409)
Check 'subcategory inherits the attribute' (@((Call GET "/api/catalog/categories/$($sc.Json.id)/attributes").Json | % { $_.name }) -contains 'Format')
Check 'cannot deactivate a category that has active subcategories (409)' ((Call PUT "/api/admin/categories/$($nc.Json.id)" @{ name = "Books $stamp"; status = 'INACTIVE' } $null $adm).Code -eq 409)
Check 'deactivate subcategory then parent' ((Call PUT "/api/admin/categories/$($sc.Json.id)" @{ name = "Fiction $stamp"; status = 'INACTIVE' } $null $adm).Code -eq 200 -and (Call PUT "/api/admin/categories/$($nc.Json.id)" @{ name = "Books $stamp"; status = 'INACTIVE' } $null $adm).Code -eq 200)
Check 'inactive categories disappear from the public tree' (-not ((Call GET '/api/catalog/categories').Json.id -contains $nc.Json.id))
Check 'cannot deactivate a category used by products (409)' ((Call PUT "/api/admin/categories/$($mob.id)" @{ name = 'Mobiles'; status = 'INACTIVE' } $null $adm).Code -eq 409)
Check 'delete attribute' ((Call DELETE "/api/admin/attributes/$($at.Json.id)" $null $null $adm).Code -eq 204)

Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
Summary
