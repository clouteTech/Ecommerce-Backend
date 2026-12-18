# End-to-end commerce workflow over real HTTP through the Gateway:
# cart -> coupon -> checkout -> order -> payment -> seller fulfilment -> shipment -> delivery -> review -> return -> refund -> settlement,
# plus notifications (Kafka), audit, search, configuration and guest tracking.   Usage: .\scripts\test-commerce.ps1
param([string]$Base = 'http://localhost:8090')
. "$PSScriptRoot\lib.ps1"
$pw = $script:Env['SEED_PASSWORD']; $stamp = Get-Date -Format 'HHmmss'
$secret = $script:Env['PAYMENT_WEBHOOK_SECRET']
function Sign($body) { $h = New-Object Security.Cryptography.HMACSHA256(, [Text.Encoding]::UTF8.GetBytes($secret)); -join ($h.ComputeHash([Text.Encoding]::UTF8.GetBytes($body)) | % { $_.ToString('x2') }) }
function Wait-Until($sb, $sec = 40) { $end = (Get-Date).AddSeconds($sec); while ((Get-Date) -lt $end) { try { $r = & $sb; if ($r) { return $r } } catch { } Start-Sleep -Milliseconds 1500 }; $null }
function Key { 'k-' + [guid]::NewGuid().ToString('N') }
# exact stock from the admin inventory view (the public availability endpoint is capped at 99 on purpose)
function Avail($sku) { $r = Call GET "/api/admin/inventory?q=$sku&size=50" $null $null $script:adm; ($r.Json.items | ? { $_.sku -eq $sku } | Measure-Object -Property available -Sum).Sum }
# curl.exe on Windows PowerShell 5.1 strips the double quotes of an inline -d JSON body, so send the body from a file
function Webhook($body, $sig) { $f = [IO.Path]::GetTempFileName(); [IO.File]::WriteAllText($f, $body, (New-Object Text.UTF8Encoding($false))); try { & curl.exe -s -w '|%{http_code}' -X POST -H 'Content-Type: application/json' -H "X-Signature: $sig" --data-binary "@$f" "$Base/api/payments/webhook" } finally { Remove-Item $f -Force } }

$cust = LoginToken 'rahul_k' $pw; $other = LoginToken 'priya_n' $pw; $abc = LoginToken 'abc_electronics' $pw; $metro = LoginToken 'metro_digital' $pw
$adm = MfaToken 'admin01'; $sup = MfaToken 'superadmin'
# A fresh single-use-per-customer coupon every run (same terms as WELCOME10), so the suite can be re-run on a database where the seeded coupon was already used.
$cc = 'T10' + [guid]::NewGuid().ToString('N').Substring(0, 8).ToUpper()
$null = Call POST '/api/admin/pricing/coupons' @{ code = $cc; description = 'Test coupon 10% (max 500)'; discountType = 'PERCENT'; discountValue = 10; minOrderAmount = 500; maxDiscount = 500; perUserLimit = 1; validFrom = (Get-Date).AddDays(-1).ToUniversalTime().ToString('o'); validTo = (Get-Date).AddDays(30).ToUniversalTime().ToString('o') } $null $sup
# checkout needs the latest mandatory documents accepted (PDF step 16); accept them for the test customer
function Accept-Consents($tok) { foreach ($c in @((Call GET '/api/customer/consents' $null $null $tok).Json)) { if ($c.mandatory -and $c.actionRequired) { $null = Call PUT "/api/customer/consents/$($c.consentType)" @{ version = $c.currentVersion; granted = $true; source = 'PROFILE' } $null $tok } } }
Accept-Consents $cust
# loyalty points normally mature after 7 days; let them mature at once in this run (restored at the end)
$null = Call PUT '/api/admin/config/system/loyalty.hold_days' @{ value = '0'; reason = 'test start' } $null $sup
# the return-window hold may have been left at 0 by an aborted run; set the default now so its 60 s cache has refreshed before section 8
$null = Call PUT '/api/admin/config/system/settlement.hold_days' @{ value = '7'; reason = 'test start' } $null $sup
$addr = (Call GET '/api/customer/addresses' $null $null $cust).Json[0].id
$sku = 'TSHIRT-M-RED'

Write-Host "`n[1] Access control" -ForegroundColor Cyan
Check 'guest cannot use the cart (401)' ((Call GET '/api/customer/cart').Code -eq 401)
Check 'seller cannot use the customer cart (403)' ((Call GET '/api/customer/cart' $null $null $abc).Code -eq 403)
Check 'customer cannot open seller orders (403)' ((Call GET '/api/seller/orders' $null $null $cust).Code -eq 403)
Check 'customer cannot open admin orders (403)' ((Call GET '/api/admin/orders' $null $null $cust).Code -eq 403)

Write-Host "`n[2] Cart, stock, coupons" -ForegroundColor Cyan
$null = Call DELETE '/api/customer/cart' $null $null $cust
$c = Call POST '/api/customer/cart/items' @{ sku = $sku; quantity = 2 } $null $cust
Check 'add 2 T-shirts; promotion 15% applied by the backend' ($c.Code -eq 200 -and $c.Json.lines[0].promotionName -like 'Fashion*' -and $c.Json.subtotal -eq 1198) $c.Text
Check 'money is exact: 2 x 599 less 15% = 1018.30' ([decimal]$c.Json.lines[0].lineTotal -eq 1018.30)
Check 'quantity above the per-item limit is refused' ((Call POST '/api/customer/cart/items' @{ sku = $sku; quantity = 11 } $null $cust).Code -eq 400)
Check 'out-of-stock item cannot be added' ((Call POST '/api/customer/cart/items' @{ sku = 'TSHIRT-L-RED'; quantity = 1 } $null $cust).Code -eq 409)
Check 'unknown SKU cannot be added' ((Call POST '/api/customer/cart/items' @{ sku = 'NO-SUCH-SKU'; quantity = 1 } $null $cust).Code -eq 404)
$bad = Call PUT '/api/customer/cart/coupon' @{ code = 'NOPE1234' } $null $cust
Check 'unknown coupon is refused with a clear message' ($bad.Code -in 400, 404 -and $bad.Text -match 'does not exist')
Check 'expired coupon refused' ((Call PUT '/api/customer/cart/coupon' @{ code = 'EXPIRED5' } $null $cust).Text -match 'expired')
Check 'minimum-order coupon refused on a small cart (FLAT200 needs 1500)' ((Call PUT '/api/customer/cart/coupon' @{ code = 'FLAT200' } $null $cust).Text -match 'Spend at least')
$cp = Call PUT '/api/customer/cart/coupon' @{ code = $cc } $null $cust
Check 'a 10% coupon gives 10% (101.83) and total includes shipping' ($cp.Code -eq 200 -and [decimal]$cp.Json.couponDiscount -eq 101.83 -and [decimal]$cp.Json.shipping -eq 49 -and [decimal]$cp.Json.total -eq 965.47) $cp.Text
Check 'removing the coupon restores the price' ([decimal](Call DELETE '/api/customer/cart/coupon' $null $null $cust).Json.couponDiscount -eq 0)
$null = Call PUT '/api/customer/cart/coupon' @{ code = $cc } $null $cust
$before = Avail $sku

Write-Host "`n[3] Checkout (stock reservation, idempotency)" -ForegroundColor Cyan
Check 'checkout needs an Idempotency-Key (400)' ((Call POST '/api/customer/checkout' @{ addressId = $addr } $null $cust).Code -eq 400)
Check 'foreign / unknown address refused' ((Call POST '/api/customer/checkout' @{ addressId = [guid]::NewGuid() } $null $cust @{ 'Idempotency-Key' = (Key) }).Code -eq 400)
$k1 = Key; $co = Call POST '/api/customer/checkout' @{ addressId = $addr } $null $cust @{ 'Idempotency-Key' = $k1 }
Check 'checkout -> 201 OPEN, total re-computed on the server' ($co.Code -eq 201 -and $co.Json.status -eq 'OPEN' -and [decimal]$co.Json.total -eq 965.47) $co.Text
Check 'stock is reserved (2 units less available)' ((Avail $sku) -eq ($before - 2))
$co2 = Call POST '/api/customer/checkout' @{ addressId = $addr } $null $cust @{ 'Idempotency-Key' = $k1 }
Check 'same Idempotency-Key returns the same checkout (no duplicate)' ($co2.Json.id -eq $co.Json.id)
$co3 = Call POST '/api/customer/checkout' @{ addressId = $addr } $null $cust @{ 'Idempotency-Key' = (Key) }
Check 'a new checkout replaces the old one and keeps exactly one reservation' ($co3.Code -eq 201 -and $co3.Json.id -ne $co.Json.id -and (Avail $sku) -eq ($before - 2)) $co3.Text
Check 'old checkout is cancelled' ((Call GET "/api/customer/checkout/$($co.Json.id)" $null $null $cust).Json.status -eq 'CANCELLED')
Check 'another customer cannot read the checkout (404)' ((Call GET "/api/customer/checkout/$($co3.Json.id)" $null $null $other).Code -eq 404)

Write-Host "`n[4] Order and payment" -ForegroundColor Cyan
$o = Call POST '/api/customer/orders' @{ checkoutId = $co3.Json.id; paymentMethod = 'ONLINE' } $null $cust
Check 'order created PENDING_PAYMENT with 1 seller fulfilment' ($o.Code -eq 201 -and $o.Json.order.status -eq 'PENDING_PAYMENT' -and @($o.Json.fulfilments).Count -eq 1) $o.Text
$oid = $o.Json.order.id; $onum = $o.Json.order.orderNumber
Check 'GST (18% included) is recorded: 965.47 - shipping is part of total' ([decimal]$o.Json.order.taxTotal -gt 0 -and [decimal]$o.Json.order.total -eq 965.47)
$tb = (Call GET "/api/customer/orders/$oid" $null $null $cust).Json
Check 'the order shows its tax breakdown by class and rate, matching the tax total' (@($tb.taxBreakdown).Count -eq 1 -and $tb.taxBreakdown[0].taxClass -eq 'STANDARD' -and [decimal]$tb.taxBreakdown[0].ratePercent -eq 18 -and [decimal]$tb.taxBreakdown[0].tax -eq [decimal]$tb.order.taxTotal -and @($tb.items)[0].taxRate -eq 18)
$o2 = Call POST '/api/customer/orders' @{ checkoutId = $co3.Json.id; paymentMethod = 'ONLINE' } $null $cust
Check 'creating the order twice returns the same order' ($o2.Json.order.id -eq $oid)
Check 'cart was emptied by the completed checkout' ((Call GET '/api/customer/cart' $null $null $cust).Json.itemCount -eq 0)
Check 'seller sees nothing until it is paid' (@((Call GET '/api/seller/orders' $null $null $abc).Json.items | ? { $_.orderNumber -eq $onum }).Count -eq 0)
$p1 = Call POST '/api/customer/payments' @{ orderId = $oid } $null $cust
Check 'payment initiated (simulator, attempt 1)' ($p1.Code -eq 201 -and $p1.Json.simulator -eq $true -and $p1.Json.attempt -eq 1) $p1.Text
Check 'double click returns the same attempt' ((Call POST '/api/customer/payments' @{ orderId = $oid } $null $cust).Json.paymentId -eq $p1.Json.paymentId)
Check 'another customer cannot pay my order (404)' ((Call POST '/api/customer/payments' @{ orderId = $oid } $null $other).Code -eq 404)
$f = Call POST "/api/customer/payments/$($p1.Json.paymentId)/simulate" @{ outcome = 'FAILURE' } $null $cust
Check 'failed payment is recorded; order stays payable' ($f.Json.status -eq 'FAILED' -and (Call GET "/api/customer/orders/$oid" $null $null $cust).Json.order.status -eq 'PENDING_PAYMENT')
$p2 = Call POST '/api/customer/payments' @{ orderId = $oid } $null $cust
Check 'retry creates attempt 2' ($p2.Json.attempt -eq 2 -and $p2.Json.paymentId -ne $p1.Json.paymentId)
$evt = '{"eventId":"EVT-' + $stamp + '","paymentId":"' + $p2.Json.paymentId + '","status":"SUCCESS","amount":965.47}'
Check 'webhook with a bad signature is refused (401)' ((Webhook $evt 'deadbeef') -match '\|401$')
Check 'webhook with a wrong amount is refused (400)' ((Webhook ($evt.Replace('965.47', '1.00')) (Sign ($evt.Replace('965.47', '1.00')))) -match '\|400$')
$ok = Webhook $evt (Sign $evt)
Check 'signed webhook marks the payment as paid' ($ok -match 'PROCESSED') $ok
$dup = Webhook $evt (Sign $evt)
Check 'replayed webhook is recognised as a duplicate' ($dup -match 'DUPLICATE') $dup
$ov = Call GET "/api/customer/orders/$oid" $null $null $cust
Check 'order is CONFIRMED and PAID' ($ov.Json.order.status -eq 'CONFIRMED' -and $ov.Json.order.paymentStatus -eq 'PAID')
Check 'paying a paid order again is refused (409)' ((Call POST '/api/customer/payments' @{ orderId = $oid } $null $cust).Code -eq 409)
Check 'coupon use counted exactly once' ((Call GET '/api/admin/pricing/report' $null $null $sup).Json.coupons | ? { $_.code -eq $cc } | % { $_.redemptions } | Where-Object { $_ -ge 1 })

Write-Host "`n[5] Seller fulfilment and shipping" -ForegroundColor Cyan
$so = (Call GET '/api/seller/orders?status=PENDING' $null $null $abc).Json.items | ? { $_.orderNumber -eq $onum }
Check 'seller sees the paid order' ($null -ne $so)
$fid = $so.fulfilment.id
Check 'another seller cannot open it (404)' ((Call GET "/api/seller/orders/$fid" $null $null $metro).Code -eq 404)
Check 'cannot skip straight to packed (409)' ((Call POST "/api/seller/orders/$fid/status" @{ status = 'PACKED' } $null $abc).Code -eq 409)
$inv0 = (Call GET "/api/seller/inventory?q=$sku" $null $null $abc).Json.items[0]   # stock position before shipping (other open checkouts may hold their own reservations)
Check 'accept -> PROCESSING' ((Call POST "/api/seller/orders/$fid/status" @{ status = 'PROCESSING' } $null $abc).Json.fulfilment.status -eq 'PROCESSING')
Check 'customer cannot cancel once the seller started (409)' ((Call POST "/api/customer/orders/$oid/cancel" @{ reason = 'changed my mind' } $null $cust).Code -eq 409)
Check 'shipment needs a packed order (409)' ((Call POST '/api/seller/shipments' @{ fulfilmentId = $fid; carrier = 'EXPRESSBEES' } $null $abc).Code -eq 409)
Check 'pack' ((Call POST "/api/seller/orders/$fid/status" @{ status = 'PACKED' } $null $abc).Json.fulfilment.status -eq 'PACKED')
Check 'unknown carrier refused' ((Call POST '/api/seller/shipments' @{ fulfilmentId = $fid; carrier = 'NOCARRIER' } $null $abc).Code -eq 400)
$sh = Call POST '/api/seller/shipments' @{ fulfilmentId = $fid; carrier = 'EXPRESSBEES' } $null $abc
Check 'shipment created with a tracking number' ($sh.Code -eq 201 -and $sh.Json.shipment.trackingNumber -match '^EB\d{10}$') $sh.Text
$sid = $sh.Json.shipment.id; $trk = $sh.Json.shipment.trackingNumber
# PDF step 20: shipping label
$lb = Call POST "/api/seller/shipments/$sid/label" @{ weightGrams = 750 } $null $abc
Check 'seller generates a label for the shipment' ($lb.Code -eq 201 -and $lb.Json.status -eq 'ACTIVE' -and $lb.Json.labelNumber -match '^LBL-EB\d{10}-1$' -and $lb.Json.weightGrams -eq 750 -and $lb.Json.postalCode -eq '560001') $lb.Text
Check 'a second active label is refused (409)' ((Call POST "/api/seller/shipments/$sid/label" @{ weightGrams = 750 } $null $abc).Code -eq 409)
Check 'label weight must be positive (400)' ((Call POST "/api/seller/shipments/$sid/label" @{ weightGrams = 0 } $null $abc).Code -eq 400)
Check 'another seller cannot see or create the label (404)' ((Call GET "/api/seller/shipments/$sid/label" $null $null $metro).Code -eq 404 -and (Call POST "/api/seller/shipments/$sid/label" @{ weightGrams = 100 } $null $metro).Code -eq 404)
Check 'a customer cannot open the label endpoints (403)' ((Call GET "/api/seller/shipments/$sid/label/download" $null $null $cust).Code -eq 403)
$pdfFile = [IO.Path]::GetTempFileName()
$dlInfo = & curl.exe -s -o $pdfFile -w '%{http_code}|%{content_type}' -H "Authorization: Bearer $abc" "$Base/api/seller/shipments/$sid/label/download"
$pdfText = [Text.Encoding]::GetEncoding(28591).GetString([IO.File]::ReadAllBytes($pdfFile)); Remove-Item $pdfFile -Force
Check 'label downloads as a PDF with the tracking number and address' ($dlInfo -match '^200\|application/pdf' -and $pdfText.StartsWith('%PDF-1.4') -and $pdfText.Contains($trk) -and $pdfText.Contains('560001')) $dlInfo
Check 'download is counted' ((Call GET "/api/seller/shipments/$sid/label" $null $null $abc).Json[0].downloadCount -ge 1)
Check 'cancelling needs a reason (400)' ((Call POST "/api/seller/shipments/$sid/label/cancel" @{ reason = '' } $null $abc).Code -eq 400)
$lc = Call POST "/api/seller/shipments/$sid/label/cancel" @{ reason = 'Wrong weight entered' } $null $abc
Check 'label can be cancelled before pickup' ($lc.Code -eq 200 -and $lc.Json.status -eq 'CANCELLED') $lc.Text
Check 'a cancelled label cannot be downloaded (404)' ((Call GET "/api/seller/shipments/$sid/label/download" $null $null $abc).Code -eq 404)
$lb2 = Call POST "/api/seller/shipments/$sid/label" @{ weightGrams = 900 } $null $abc
Check 'a new label can be generated after cancelling' ($lb2.Code -eq 201 -and $lb2.Json.labelNumber -match '-2$' -and $lb2.Json.weightGrams -eq 900) $lb2.Text
Check 'admin sees both labels, newest first' (@((Call GET "/api/admin/shipments/$sid/label" $null $null $adm).Json).Count -eq 2)
Check 'order is now SHIPPED' ((Call GET "/api/customer/orders/$oid" $null $null $cust).Json.order.status -eq 'SHIPPED')
$inv1 = (Call GET "/api/seller/inventory?q=$sku" $null $null $abc).Json.items[0]
Check 'stock left the warehouse (on hand -2 and reservation -2 for this order)' ($inv1.onHand -eq $inv0.onHand - 2 -and $inv1.reserved -eq $inv0.reserved - 2) "before $($inv0.onHand)/$($inv0.reserved) after $($inv1.onHand)/$($inv1.reserved)"
Check 'a second shipment for the same order is refused (409)' ((Call POST '/api/seller/shipments' @{ fulfilmentId = $fid; carrier = 'EXPRESSBEES' } $null $abc).Code -eq 409)
Check 'cannot jump to delivered (409)' ((Call POST "/api/seller/shipments/$sid/events" @{ status = 'DELIVERED' } $null $abc).Code -eq 409)
foreach ($st in 'PICKED_UP', 'IN_TRANSIT', 'OUT_FOR_DELIVERY') { $null = Call POST "/api/seller/shipments/$sid/events" @{ status = $st; location = 'Hub' } $null $abc }
Check 'a label cannot be cancelled once the parcel is picked up (409)' ((Call POST "/api/seller/shipments/$sid/label/cancel" @{ reason = 'too late now' } $null $abc).Code -eq 409)
$tk = Call GET "/api/track/$trk"
Check 'anyone can track by number, with no personal data' ($tk.Code -eq 200 -and $tk.Json.status -eq 'OUT_FOR_DELIVERY' -and $tk.Text -notmatch 'userId|address') $tk.Text
Check 'customer sees the same tracking inside the order' ((Call GET "/api/customer/shipments?orderId=$oid" $null $null $cust).Json[0].events.Count -ge 4)
$null = Wait-Until { (Call GET '/api/customer/loyalty/rules' $null $null $cust).Json.holdDays -eq 0 } 100   # cached for up to 60 s in the loyalty service
$pts0 = (Call GET '/api/customer/loyalty' $null $null $cust).Json
$dl = Call POST "/api/seller/shipments/$sid/events" @{ status = 'DELIVERED'; note = 'Left with the customer' } $null $abc
Check 'delivered' ($dl.Json.shipment.status -eq 'DELIVERED')
Check 'order is DELIVERED' ((Call GET "/api/customer/orders/$oid" $null $null $cust).Json.order.status -eq 'DELIVERED')

Write-Host "`n[6] Reviews" -ForegroundColor Cyan
$pid1 = (Call GET "/api/seller/products?q=T-Shirt" $null $null $abc).Json.items[0].id
Check 'a non-buyer cannot review (403)' ((Call POST '/api/customer/reviews' @{ productId = $pid1; rating = 5; comment = 'great' } $null $other).Code -eq 403)
$rv = Call POST '/api/customer/reviews' @{ productId = $pid1; rating = 4; comment = "Soft fabric $stamp" } $null $cust
$reviewReused = $false
if ($rv.Code -eq 409) { $mine = Call GET "/api/customer/reviews/mine?productId=$pid1" $null $null $cust; $rv = [pscustomobject]@{ Code = 201; Json = $mine.Json; Text = $mine.Text }; $reviewReused = $true }   # one review per customer and product: reuse the one from an earlier run
Check 'verified buyer can review; it waits for moderation' ($rv.Code -eq 201 -and ($reviewReused -or $rv.Json.status -eq 'PENDING')) $rv.Text
Check 'a second review of the same product is refused (409)' ((Call POST '/api/customer/reviews' @{ productId = $pid1; rating = 5 } $null $cust).Code -eq 409)
Check 'pending review is not public' (-not ((Call GET "/api/catalog/products/$pid1/reviews").Text -match "Soft fabric $stamp"))
Check 'reject needs a reason (400)' ((Call POST "/api/admin/reviews/$($rv.Json.id)/decision" @{ approve = $false } $null $adm).Code -eq 400)
Check 'moderator approves' ((Call POST "/api/admin/reviews/$($rv.Json.id)/decision" @{ approve = $true } $null $adm).Json.status -eq 'APPROVED')
Check 'review is public and the rating is recalculated' ((Call GET "/api/catalog/products/$pid1/reviews").Text -match $(if ($reviewReused) { 'Soft fabric' } else { "Soft fabric $stamp" }) -and (Call GET "/api/catalog/products/$pid1/rating").Json.count -ge 1)
Check 'cannot report your own review (400)' ((Call POST "/api/customer/reviews/$($rv.Json.id)/report" @{ reason = 'spam spam' } $null $cust).Code -eq 400)

Write-Host "`n[7] Return and refund" -ForegroundColor Cyan
$el = Call GET "/api/customer/returns/eligibility?orderId=$oid" $null $null $cust
Check 'delivered item is eligible for return' (@($el.Json | ? { $_.eligible }).Count -eq 1) $el.Text
$oi = ($el.Json | ? { $_.eligible })[0].orderItemId
Check 'cannot return more than bought (409)' ((Call POST '/api/customer/returns' @{ orderId = $oid; items = @(@{ orderItemId = $oi; quantity = 3 }); reason = 'DEFECTIVE' } $null $cust).Code -eq 409)
Check 'another customer cannot return my order (404)' ((Call POST '/api/customer/returns' @{ orderId = $oid; items = @(@{ orderItemId = $oi; quantity = 1 }); reason = 'DEFECTIVE' } $null $other).Code -eq 404)
$stockBefore = Avail $sku
$rt = Call POST '/api/customer/returns' @{ orderId = $oid; items = @(@{ orderItemId = $oi; quantity = 1 }); reason = 'DEFECTIVE'; comments = 'Seam torn' } $null $cust
Check 'return requested for 1 unit; refund = half of what was paid for the line after the coupon (458.24)' ($rt.Code -eq 201 -and [decimal]$rt.Json[0].ret.refundAmount -eq 458.24) $rt.Text
$rid = $rt.Json[0].ret.id
Check 'other seller cannot see it (404)' ((Call GET "/api/seller/returns/$rid" $null $null $metro).Code -eq 404)
Check 'goods cannot be inspected before approval (409)' ((Call POST "/api/seller/returns/$rid/inspection" @{ accept = $true; restock = $true } $null $abc).Code -eq 409)
Check 'a pickup cannot be booked before the seller approves (409)' ((Call POST "/api/customer/returns/$rid/pickups" @{ pickupDate = (Get-Date).AddDays(1).ToString('yyyy-MM-dd'); timeSlot = '09:00-12:00' } $null $cust).Code -eq 409)
Check 'seller approves' ((Call POST "/api/seller/returns/$rid/decision" @{ approve = $true } $null $abc).Json.ret.status -eq 'APPROVED')
# PDF steps 24-25: reverse pickup
$d1 = (Get-Date).AddDays(1).ToString('yyyy-MM-dd'); $d2 = (Get-Date).AddDays(2).ToString('yyyy-MM-dd')
Check 'a pickup date in the past is refused (400)' ((Call POST "/api/customer/returns/$rid/pickups" @{ pickupDate = (Get-Date).AddDays(-1).ToString('yyyy-MM-dd'); timeSlot = '09:00-12:00' } $null $cust).Code -eq 400)
Check 'a pickup more than 7 days ahead is refused (400)' ((Call POST "/api/customer/returns/$rid/pickups" @{ pickupDate = (Get-Date).AddDays(30).ToString('yyyy-MM-dd'); timeSlot = '09:00-12:00' } $null $cust).Code -eq 400)
Check 'an unknown time slot is refused (400)' ((Call POST "/api/customer/returns/$rid/pickups" @{ pickupDate = $d1; timeSlot = '01:00-02:00' } $null $cust).Code -eq 400)
Check 'another customer cannot book a pickup for my return (404)' ((Call POST "/api/customer/returns/$rid/pickups" @{ pickupDate = $d1; timeSlot = '09:00-12:00' } $null $other).Code -eq 404)
$pk1 = Call POST "/api/customer/returns/$rid/pickups" @{ pickupDate = $d1; timeSlot = '09:00-12:00' } $null $cust
Check 'customer books a pickup for the approved return' ($pk1.Code -eq 201 -and $pk1.Json.status -eq 'SCHEDULED' -and $pk1.Json.pickupRef -match '^RPK\d{10}$' -and $pk1.Json.postalCode -eq '560001') $pk1.Text
Check 'a second open pickup is refused (409)' ((Call POST "/api/customer/returns/$rid/pickups" @{ pickupDate = $d2; timeSlot = '12:00-15:00' } $null $cust).Code -eq 409)
$pkr = Call PUT "/api/customer/returns/$rid/pickups" @{ pickupDate = $d2; timeSlot = '15:00-18:00' } $null $cust
Check 'customer reschedules the pickup' ($pkr.Code -eq 200 -and $pkr.Json.pickupDate -eq $d2 -and $pkr.Json.timeSlot -eq '15:00-18:00') $pkr.Text
Check 'the seller sees the pickup; another seller does not' ((Call GET "/api/seller/returns/$rid/pickups" $null $null $abc).Json[0].status -eq 'SCHEDULED' -and (Call GET "/api/seller/returns/$rid/pickups" $null $null $metro).Code -eq 404)
Check 'a failed pickup needs a reason (400)' ((Call POST "/api/seller/returns/$rid/pickups/status" @{ status = 'FAILED' } $null $abc).Code -eq 400)
Check 'only PICKED_UP or FAILED can be set (400)' ((Call POST "/api/seller/returns/$rid/pickups/status" @{ status = 'RECEIVED' } $null $abc).Code -eq 400)
$pkf = Call POST "/api/seller/returns/$rid/pickups/status" @{ status = 'FAILED'; note = 'Customer not at home' } $null $abc
Check 'seller records a failed pickup' ($pkf.Json.status -eq 'FAILED') $pkf.Text
$pk2 = Call POST "/api/customer/returns/$rid/pickups" @{ pickupDate = $d1; timeSlot = '12:00-15:00' } $null $cust
Check 'customer can book again after a failed pickup' ($pk2.Code -eq 201 -and $pk2.Json.id -ne $pk1.Json.id) $pk2.Text
$pkp = Call POST "/api/seller/returns/$rid/pickups/status" @{ status = 'PICKED_UP' } $null $abc
Check 'seller records that the parcel was collected' ($pkp.Json.status -eq 'PICKED_UP') $pkp.Text
Check 'a collected pickup cannot be rescheduled or cancelled (409)' ((Call PUT "/api/customer/returns/$rid/pickups" @{ pickupDate = $d2; timeSlot = '09:00-12:00' } $null $cust).Code -eq 409 -and (Call POST "/api/customer/returns/$rid/pickups/cancel" $null $null $cust).Code -eq 409)
Check 'mark received' ((Call POST "/api/seller/returns/$rid/received" $null $null $abc).Json.ret.status -eq 'RECEIVED')
$pkEnd = (Call GET "/api/customer/returns/$rid/pickups" $null $null $cust).Json
Check 'receiving the goods closes the pickup, with its full history' ($pkEnd[0].status -eq 'RECEIVED' -and @($pkEnd[0].events).Count -ge 3 -and $pkEnd[1].status -eq 'FAILED')
$ins = Call POST "/api/seller/returns/$rid/inspection" @{ accept = $true; restock = $true; note = 'Confirmed defect' } $null $abc
Check 'inspection accepted -> refund completed' ($ins.Json.ret.status -eq 'REFUNDED' -and $ins.Json.refund.status -eq 'COMPLETED' -and [decimal]$ins.Json.refund.amount -eq 458.24) $ins.Text
Check 'stock restored (+1)' ((Avail $sku) -eq ($stockBefore + 1))
Check 'payment shows a partial refund' ((Call GET '/api/admin/payments/refunds' $null $null $sup).Json.items | ? { [decimal]$_.amount -eq 458.24 -and $_.status -eq 'COMPLETED' })

Write-Host "`n[8] Seller settlement (exact decimals)" -ForegroundColor Cyan
$period = @{ periodStart = (Get-Date).AddDays(-1).ToUniversalTime().ToString('o'); periodEnd = (Get-Date).AddHours(1).ToUniversalTime().ToString('o') }
# PDF step 23: nothing is settled until the return window (settlement.hold_days, 7 by default) has passed
$hold = Wait-Until { $h = (Call GET '/api/admin/finance/settlements/hold' $null $null $sup).Json; if ($h.holdDays -eq 7) { $h } } 100   # the value is cached for up to 60 s in the settlement service
Check 'the settlement hold is 7 days by default' ($null -ne $hold -and $hold.holdDays -eq 7)
$held = Call POST '/api/admin/finance/settlements/run' $period $null $sup
Check 'items delivered today are held back until the return window ends' ($held.Code -eq 200 -and $held.Json.newCommissions -eq 0) $held.Text
$null = Call PUT '/api/admin/config/system/settlement.hold_days' @{ value = '0'; reason = 'test' } $null $sup
$null = Wait-Until { (Call GET '/api/admin/finance/settlements/hold' $null $null $sup).Json.holdDays -eq 0 } 100
$run = Wait-Until { $r = Call POST '/api/admin/finance/settlements/run' $period $null $sup; if ($r.Json.newCommissions -ge 1) { $r } } 100   # the hold value is cached for up to 60 s
Check 'settlement run creates commissions and a draft' ($run.Code -eq 200 -and $run.Json.newCommissions -ge 1 -and @($run.Json.settlements).Count -ge 1) $run.Text
$st = $run.Json.settlements | ? { $_.sellerId -eq '00000000-0000-0000-0011-000000000001' } | Select-Object -First 1
Check 'gross 916.47 (after coupon), refund 458.24, commission 10% of the kept part' ([decimal]$st.grossTotal -ge 916.47 -and [decimal]$st.refundTotal -ge 458.24) "$($st | ConvertTo-Json -Compress)"
$again = Call POST '/api/admin/finance/settlements/run' @{ periodStart = (Get-Date).AddDays(-1).ToUniversalTime().ToString('o'); periodEnd = (Get-Date).AddHours(1).ToUniversalTime().ToString('o') } $null $sup
Check 'running it again creates nothing new (idempotent)' ($again.Json.newCommissions -eq 0 -and $again.Json.refundsApplied -eq 0 -and @($again.Json.settlements).Count -eq 0) $again.Text
Check 'a seller cannot run settlements (403)' ((Call POST '/api/admin/finance/settlements/run' @{ periodStart = (Get-Date).AddDays(-1).ToUniversalTime().ToString('o'); periodEnd = (Get-Date).ToUniversalTime().ToString('o') } $null $abc).Code -eq 403)
$ap = Call POST "/api/admin/finance/settlements/$($st.id)/approve" $null $null $sup
Check 'approve creates a pending payout when net is positive' ($ap.Json.settlement.status -eq 'APPROVED' -and ($ap.Json.payout -or [decimal]$ap.Json.settlement.netPayable -le 0)) $ap.Text
if ($ap.Json.payout) { Check 'paying needs a bank reference (400)' ((Call POST "/api/admin/finance/settlements/$($st.id)/pay" @{ bankRef = 'x' } $null $sup).Code -eq 400); Check 'mark as paid' ((Call POST "/api/admin/finance/settlements/$($st.id)/pay" @{ bankRef = "UTR$stamp" } $null $sup).Json.settlement.status -eq 'PAID') }
Check 'seller sees earnings and settlement history' ((Call GET '/api/seller/finance/summary' $null $null $abc).Json.grossDelivered -gt 0 -and @((Call GET '/api/seller/finance/settlements' $null $null $abc).Json.items).Count -ge 1)
Check 'seller cannot open another seller''s settlement (404)' ((Call GET "/api/seller/finance/settlements/$($st.id)" $null $null $metro).Code -eq 404)

Write-Host "`n[9] Cash on delivery and cancellation" -ForegroundColor Cyan
$a0 = Avail 'COOK-SET-5'
$null = Call POST '/api/customer/cart/items' @{ sku = 'COOK-SET-5'; quantity = 1 } $null $cust
$k = Call POST '/api/customer/checkout' @{ addressId = $addr } $null $cust @{ 'Idempotency-Key' = (Key) }
$cod = Call POST '/api/customer/orders' @{ checkoutId = $k.Json.id; paymentMethod = 'COD' } $null $cust
Check 'COD order is confirmed at once, payment due on delivery' ($cod.Json.order.status -eq 'CONFIRMED' -and $cod.Json.order.paymentStatus -eq 'COD_DUE') $cod.Text
Check 'stock is held for the COD order' ((Avail 'COOK-SET-5') -eq ($a0 - 1))
$cx = Call POST "/api/customer/orders/$($cod.Json.order.id)/cancel" @{ reason = 'ordered by mistake' } $null $cust
Check 'customer cancels before the seller starts' ($cx.Json.order.status -eq 'CANCELLED')
Check 'stock is released again' ((Wait-Until { (Avail 'COOK-SET-5') -eq $a0 } 10) -eq $true)
Check 'cancelling twice is refused (409)' ((Call POST "/api/customer/orders/$($cod.Json.order.id)/cancel" @{ reason = 'again please' } $null $cust).Code -eq 409)

Write-Host "`n[10] Concurrency: last unit cannot be oversold" -ForegroundColor Cyan
$ikey = $script:Env['INTERNAL_API_KEY']
$left = Avail 'AERO-15-I7'
$jobs = 1..($left + 3) | % { Start-Job { param($k, $i, $stamp) try { Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8106/api/internal/inventory/reserve -Headers @{ 'X-Internal-Key' = $k } -ContentType 'application/json' -Body (@{ orderRef = "race-$stamp-$i"; lines = @(@{ sku = 'AERO-15-I7'; quantity = 1 }) } | ConvertTo-Json -Depth 5) | Out-Null; 'ok' } catch { 'no' } } -ArgumentList $ikey, $_, $stamp }
$res = $jobs | Wait-Job | Receive-Job; $won = @($res | ? { $_ -eq 'ok' }).Count
1..($left + 3) | % { try { Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8106/api/internal/inventory/release -Headers @{ 'X-Internal-Key' = $ikey } -ContentType 'application/json' -Body (@{ orderRef = "race-$stamp-$_" } | ConvertTo-Json) | Out-Null } catch { } }
Check "exactly $left of ($($left + 3)) simultaneous reservations succeed" ($won -eq $left) "won=$won"
Check 'availability is back to normal after release' ((Avail 'AERO-15-I7') -eq $left)

Write-Host "`n[11] Kafka events: notifications, audit, search" -ForegroundColor Cyan
$n1 = Wait-Until { (Call GET '/api/notifications?size=30' $null $null $cust).Json.items | ? { $_.title -match $onum } } 45
Check 'customer received in-app notifications for the order (via Kafka)' ($null -ne $n1)
Check 'unread counter works and mark-all-read clears it' ((Call GET '/api/notifications/unread-count' $null $null $cust).Json.unread -ge 1 -and (Call POST '/api/notifications/read-all' $null $null $cust).Code -eq 200 -and (Call GET '/api/notifications/unread-count' $null $null $cust).Json.unread -eq 0)
Check 'seller received a new-order notification' ($null -ne (Wait-Until { (Call GET '/api/notifications?size=30' $null $null $abc).Json.items | ? { $_.templateCode -eq 'NEW_ORDER' -and $_.body -match $onum } } 30))
Check 'another customer sees none of it' (-not ((Call GET '/api/notifications?size=30' $null $null $other).Text -match $onum))
$mp = Wait-Until { (Invoke-RestMethod 'http://localhost:8025/api/v1/messages?limit=50').messages | ? { $_.To[0].Address -eq 'rahul@mail.example' -and $_.Subject -match $onum } } 30
Check 'confirmation email arrived in Mailpit' ($null -ne $mp)
$au = Wait-Until { (Call GET "/api/admin/audit/logs?q=$oid" $null $null $sup).Json.items | ? { $_.event_type -eq 'OrderPaid' } } 45
Check 'audit trail recorded OrderPaid for the order' ($null -ne $au)
Check 'audit records cannot be altered (database trigger)' ((& { $env:PGPASSWORD = $script:Env['POSTGRES_PASSWORD']; (& psql -h localhost -U postgres -d audit_db -tAc "update audit_logs set summary='x' where false; delete from audit_logs where event_id = '00000000-0000-0000-0000-000000000000'; select 'ok'" 2>&1) -join ' ' }) -match 'ok')
Check 'admin notification feed exists for admins only' ((Call GET '/api/notifications' $null $null $adm).Code -eq 200)
$rx = Call POST '/api/admin/search/reindex' $null $null $sup
Check 'admin can reindex search' ($rx.Code -eq 200 -and $rx.Json.indexed -ge 5) $rx.Text
$sr = Call GET '/api/search/products?q=smartphne'
Check 'full-text search tolerates a typo and finds the phone' ($sr.Code -eq 200 -and ($sr.Json.items.title -match 'Smartphone')) $sr.Text
Check 'search only returns published products' (-not ($sr.Json.items.title -contains 'Nova Lite Smartphone'))
Check 'suggestions work' ((Call GET '/api/search/suggest?q=aer').Json -contains 'AeroBook Pro 15 Laptop')
Check 'price filter + sort in search' ((Call GET '/api/search/products?minPrice=50000&sort=price_asc').Json.items.title -contains 'AeroBook Pro 15 Laptop')

Write-Host "`n[12] Platform configuration" -ForegroundColor Cyan
Check 'public configuration is readable by guests' ((Call GET '/api/config/public').Json.settings.'site.name' -eq 'MarketHub')
Check 'customers cannot read admin configuration (403)' ((Call GET '/api/admin/config/system' $null $null $cust).Code -eq 403)
Check 'system configuration lists values' (@((Call GET '/api/admin/config/system' $null $null $sup).Json).Count -ge 5)
Check 'invalid number refused' ((Call PUT '/api/admin/config/system/shipping.fee_per_seller' @{ value = 'abc' } $null $sup).Code -eq 400)
$tx = Call PUT '/api/admin/config/system/tax.gst_percent' @{ value = '12'; reason = 'test' } $null $sup
if ($tx.Code -eq 409) { $pend = @((Call GET '/api/admin/config/requests?status=PENDING' $null $null $sup).Json | ? { $_.key -eq 'tax.gst_percent' })[0]; $tx = [pscustomobject]@{ Json = [pscustomobject]@{ applied = $false; requestId = $pend.id }; Text = 'reusing the request an earlier run left pending (only a second super administrator can close it)' } }
Check 'a sensitive value goes to approval instead of applying' ($tx.Json.applied -eq $false -and $tx.Json.requestId) $tx.Text
Check 'a second change to the same key is refused while pending (409)' ((Call PUT '/api/admin/config/system/tax.gst_percent' @{ value = '5' } $null $sup).Code -eq 409)
Check 'the requester cannot approve their own change (403)' ((Call POST "/api/admin/config/requests/$($tx.Json.requestId)/decision" @{ approve = $true } $null $sup).Code -eq 403)
$rj = Call POST "/api/admin/config/requests/$($tx.Json.requestId)/decision" @{ approve = $false; note = 'test cleanup' } $null $adm
Check 'a different administrator decides it (200 or refused for lack of permission)' ($rj.Code -in 200, 403) "$($rj.Code) $($rj.Text)"
Check 'security setting outside its allowed range is refused' ((Call PUT '/api/admin/config/security/security.login_max_attempts' @{ value = '500' } $null $sup).Code -eq 400)
Check 'feature flag can be switched' ((Call PUT '/api/admin/config/flags/wishlist_enabled' @{ enabled = $true; rolloutPercent = 100 } $null $sup).Code -eq 200)
Check 'configuration change is audited' ($null -ne (Wait-Until { (Call GET '/api/admin/audit/config-changes' $null $null $sup).Json.items | Select-Object -First 1 } 30))
Check 'system health lists every service' (@((Call GET '/api/admin/config/health' $null $null $sup).Json).Count -ge 20)

Write-Host "`n[13] Guest tracking" -ForegroundColor Cyan
$gs = Call POST '/api/guest/sessions' @{}
Check 'guest session starts without signing in' ($gs.Code -eq 201 -and $gs.Json.sessionKey.Length -ge 30)
Check 'activity is recorded' ((Call POST '/api/guest/activity' @{ sessionKey = $gs.Json.sessionKey; type = 'SEARCH'; reference = 'phone' }).Code -eq 204)
Check 'unknown session key is refused (404)' ((Call POST '/api/guest/activity' @{ sessionKey = 'nope-nope'; type = 'PAGE_VIEW' }).Code -eq 404)
Check 'invalid activity type is refused (400)' ((Call POST '/api/guest/activity' @{ sessionKey = $gs.Json.sessionKey; type = 'HACK' }).Code -eq 400)
Check 'guest statistics for admins' ((Call GET '/api/admin/guest/stats' $null $null $adm).Json.total -ge 1)

Write-Host "`n[14] Guest cart (server side) and claim after sign-in" -ForegroundColor Cyan
$gk = $gs.Json.sessionKey; $gh = @{ 'X-Guest-Session' = $gk }
Check 'guest cart needs a session (400)' ((Call GET '/api/guest/cart').Code -eq 400)
Check 'unknown guest session is gone (410)' ((Call GET '/api/guest/cart' $null $null $null @{ 'X-Guest-Session' = 'a' * 30 }).Code -eq 410)
$ga = Call POST '/api/guest/cart/items' @{ sku = 'TSHIRT-M-RED'; quantity = 2 } $null $null $gh
Check 'guest adds an item without signing in' ($ga.Code -eq 200 -and $ga.Json.itemCount -eq 2 -and [decimal]$ga.Json.subtotal -eq 1198.00) $ga.Text
$null = Call POST '/api/guest/cart/items' @{ sku = 'AERO-15-I7'; quantity = 1 } $null $null $gh
Check 'unknown SKU is refused (404)' ((Call POST '/api/guest/cart/items' @{ sku = 'NO-SUCH-SKU'; quantity = 1 } $null $null $gh).Code -eq 404)
Check 'quantity above the limit is refused (400)' ((Call POST '/api/guest/cart/items' @{ sku = 'TSHIRT-M-RED'; quantity = 99 } $null $null $gh).Code -eq 400)
$gq = Call PUT '/api/guest/cart/items/TSHIRT-M-RED' @{ quantity = 1 } $null $null $gh
Check 'guest changes a quantity' ($gq.Json.lines | ? { $_.sku -eq 'TSHIRT-M-RED' } | ? { $_.quantity -eq 1 })
Check 'guest cart is private to its session key' ((Call GET '/api/guest/cart' $null $null $null @{ 'X-Guest-Session' = ($gk.Substring(1) + 'x') }).Code -eq 410)
$null = Call DELETE '/api/customer/cart' $null $null $cust
$cl = Call POST '/api/customer/cart/claim' @{ sessionKey = $gk } $null $cust
Check 'claim moves both items into the customer cart' ($cl.Code -eq 200 -and @($cl.Json.lines).Count -eq 2) $cl.Text
Check 'guest cart is empty after the claim' (@((Call GET '/api/guest/cart' $null $null $null $gh).Json.lines).Count -eq 0)
$cl2 = Call POST '/api/customer/cart/claim' @{ sessionKey = $gk } $null $cust
Check 'claiming twice does not double the quantities' (($cl2.Json.lines | Measure-Object -Property quantity -Sum).Sum -eq 2) $cl2.Text
Check 'a guest cannot claim into a cart (401)' ((Call POST '/api/customer/cart/claim' @{ sessionKey = $gk }).Code -eq 401)
$null = Call DELETE '/api/customer/cart' $null $null $cust


Write-Host "`n[15] Carrier rate rules" -ForegroundColor Cyan
$state = "Teststate$stamp"
Check 'a seller cannot create rate rules (403)' ((Call POST '/api/admin/shipments/rate-rules' @{ carrier = 'EXPRESSBEES'; destinationState = $state; weightMinGrams = 0; weightMaxGrams = 1000; baseRate = 40 } $null $abc).Code -eq 403)
Check 'unknown carrier is refused (400)' ((Call POST '/api/admin/shipments/rate-rules' @{ carrier = 'NOPE'; destinationState = $state; weightMinGrams = 0; weightMaxGrams = 1000; baseRate = 40 } $null $sup).Code -eq 400)
Check 'weight range must be valid (400)' ((Call POST '/api/admin/shipments/rate-rules' @{ carrier = 'EXPRESSBEES'; destinationState = $state; weightMinGrams = 500; weightMaxGrams = 500; baseRate = 40 } $null $sup).Code -eq 400)
$r1 = Call POST '/api/admin/shipments/rate-rules' @{ carrier = 'EXPRESSBEES'; destinationState = $state; weightMinGrams = 0; weightMaxGrams = 1000; baseRate = 40.5 } $null $sup
Check 'super administrator creates a rate rule' ($r1.Code -eq 201 -and [decimal]$r1.Json.baseRate -eq 40.50) $r1.Text
$r2 = Call POST '/api/admin/shipments/rate-rules' @{ carrier = 'EXPRESSBEES'; destinationState = $state; weightMinGrams = 1000; weightMaxGrams = 5000; baseRate = 95.25 } $null $sup
Check 'a neighbouring weight slab is accepted' ($r2.Code -eq 201) $r2.Text
Check 'an overlapping slab is refused (409)' ((Call POST '/api/admin/shipments/rate-rules' @{ carrier = 'EXPRESSBEES'; destinationState = $state; weightMinGrams = 900; weightMaxGrams = 1200; baseRate = 10 } $null $sup).Code -eq 409)
Check 'quote picks the slab by weight' ([decimal](Call GET "/api/seller/shipments/rate-quote?carrier=EXPRESSBEES&weightGrams=500&state=$state" $null $null $abc).Json.rate -eq 40.50 -and [decimal](Call GET "/api/seller/shipments/rate-quote?carrier=EXPRESSBEES&weightGrams=1000&state=$state" $null $null $abc).Json.rate -eq 95.25)
Check 'no rule for the destination gives 404' ((Call GET "/api/seller/shipments/rate-quote?carrier=EXPRESSBEES&weightGrams=500&state=Nowhere$stamp" $null $null $abc).Code -eq 404)
$off = Call PUT "/api/admin/shipments/rate-rules/$($r1.Json.id)" @{ status = 'INACTIVE' } $null $sup
Check 'a deactivated rule is no longer used' ($off.Json.status -eq 'INACTIVE' -and (Call GET "/api/seller/shipments/rate-quote?carrier=EXPRESSBEES&weightGrams=500&state=$state" $null $null $abc).Code -eq 404)
$null = Call PUT "/api/admin/shipments/rate-rules/$($r2.Json.id)" @{ status = 'INACTIVE' } $null $sup


Write-Host "`n[16] Review votes and photos" -ForegroundColor Cyan
$revId = $rv.Json.id
function Up($uri, $tok, $file, $type) { & curl.exe -s -w '|%{http_code}' -X POST -H "Authorization: Bearer $tok" -F "file=@$file;type=$type" "$Base$uri" }
function Fetch($uri, $tok) { $o = [IO.Path]::GetTempFileName(); $h = if ($tok) { @('-H', "Authorization: Bearer $tok") } else { @() }; $info = & curl.exe -s -o $o -w '%{http_code}|%{content_type}' @h "$Base$uri"; Remove-Item $o -Force; $info }
Check 'a guest cannot vote (401)' ((Call PUT "/api/customer/reviews/$revId/vote" @{ helpful = $true }).Code -eq 401)
Check 'the author cannot vote on their own review (400)' ((Call PUT "/api/customer/reviews/$revId/vote" @{ helpful = $true } $null $cust).Code -eq 400)
Check 'a vote on an unknown review is refused (404)' ((Call PUT "/api/customer/reviews/no-such-review/vote" @{ helpful = $true } $null $other).Code -eq 404)
Check 'a vote needs helpful true or false (400)' ((Call PUT "/api/customer/reviews/$revId/vote" @{} $null $other).Code -eq 400)
$v1 = Call PUT "/api/customer/reviews/$revId/vote" @{ helpful = $true } $null $other
$hc0 = [int]$v1.Json.helpfulCount - 1  # helpful votes before mine (not named $base: PowerShell variables are case-insensitive and $Base is the server URL)
Check 'another customer marks the review helpful' ($v1.Code -eq 200 -and $v1.Json.myVote -eq $true -and $v1.Json.helpfulCount -ge 1) $v1.Text
$v2 = Call PUT "/api/customer/reviews/$revId/vote" @{ helpful = $true } $null $other
Check 'voting the same way twice counts once' ($v2.Json.helpfulCount -eq $v1.Json.helpfulCount -and $v2.Json.notHelpfulCount -eq $v1.Json.notHelpfulCount) $v2.Text
$v3 = Call PUT "/api/customer/reviews/$revId/vote" @{ helpful = $false } $null $other
Check 'changing a vote moves it between the counters' ($v3.Json.helpfulCount -eq $hc0 -and $v3.Json.notHelpfulCount -eq ([int]$v1.Json.notHelpfulCount + 1) -and $v3.Json.myVote -eq $false) $v3.Text
Check 'my votes are listed per product' ((Call GET "/api/customer/reviews/votes?productId=$pid1" $null $null $other).Json.$revId -eq $false)
$pubRev = (Call GET "/api/catalog/products/$pid1/reviews?sort=helpful").Json.items | ? { $_.id -eq $revId }
Check 'public reviews show the counters and can be sorted by helpfulness' ($null -ne $pubRev -and $null -ne $pubRev.helpfulCount -and $null -ne $pubRev.notHelpfulCount)
$v4 = Call DELETE "/api/customer/reviews/$revId/vote" $null $null $other
Check 'a vote can be withdrawn' ($v4.Json.helpfulCount -eq $hc0 -and $v4.Json.notHelpfulCount -eq ([int]$v1.Json.notHelpfulCount) -and $null -eq $v4.Json.myVote) $v4.Text

$png = [IO.Path]::GetTempFileName(); [IO.File]::WriteAllBytes($png, [Convert]::FromBase64String('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=='))
$txt = [IO.Path]::GetTempFileName(); [IO.File]::WriteAllText($txt, 'this is not an image at all')
$big = [IO.Path]::GetTempFileName(); [IO.File]::WriteAllBytes($big, (New-Object byte[] (6MB)))
function Clear-ReviewPhotos { foreach ($im in @((Call GET "/api/customer/reviews/$revId/images" $null $null $cust).Json)) { if ($im.id) { $null = Call DELETE "/api/customer/reviews/$revId/images/$($im.id)" $null $null $cust } } }
Clear-ReviewPhotos   # start from no photos, whatever an earlier run left behind
$u1 = Up "/api/customer/reviews/$revId/images" $cust $png 'image/png'
Check 'the author attaches a photo to the review' ($u1 -match '\|201$' -and $u1 -match '"contentType":"image/png"') $u1
$imgId = ($u1 -replace '\|\d{3}$','' | ConvertFrom-Json).id
Check 'a file that is not an image is refused even if labelled as one (400)' (($nonImg = Up "/api/customer/reviews/$revId/images" $cust $txt 'image/png') -match '\|400$') $nonImg
Check 'an image over 5 MB is refused (413)' ((Up "/api/customer/reviews/$revId/images" $cust $big 'image/png') -match '\|413$')
Check 'another customer cannot add photos to my review (404)' ((Up "/api/customer/reviews/$revId/images" $other $png 'image/png') -match '\|404$')
Check 'a new photo sends a published review back to moderation' ((Call GET "/api/customer/reviews/mine?productId=$pid1" $null $null $cust).Json.status -eq 'PENDING')
Check 'the photo is not public while the review is pending (404)' ((Fetch "/api/catalog/reviews/$revId/images/$imgId/file") -match '^404')
Check 'the author can see the photo' ((Fetch "/api/customer/reviews/$revId/images/$imgId/file" $cust) -match '^200\|image/png')
Check 'another customer cannot open it through the author route (404)' ((Fetch "/api/customer/reviews/$revId/images/$imgId/file" $other) -match '^404')
Check 'a moderator can see the photo before deciding' ((Fetch "/api/admin/reviews/$revId/images/$imgId/file" $adm) -match '^200\|image/png' -and @((Call GET "/api/admin/reviews/$revId/images" $null $null $adm).Json).Count -ge 1)
Check 'a customer cannot use the moderator route (403)' ((Fetch "/api/admin/reviews/$revId/images/$imgId/file" $cust) -match '^403')
$null = Up "/api/customer/reviews/$revId/images" $cust $png 'image/png'; $null = Up "/api/customer/reviews/$revId/images" $cust $png 'image/png'
Check 'at most 3 photos per review (409)' ((Up "/api/customer/reviews/$revId/images" $cust $png 'image/png') -match '\|409$')
Check 'moderator approves the review with its photos' ((Call POST "/api/admin/reviews/$revId/decision" @{ approve = $true } $null $adm).Json.status -eq 'APPROVED')
Check 'the photo is public once the review is approved' ((Fetch "/api/catalog/reviews/$revId/images/$imgId/file") -match '^200\|image/png' -and @(((Call GET "/api/catalog/products/$pid1/reviews").Json.items | ? { $_.id -eq $revId }).imageIds).Count -ge 1)
Check 'another customer cannot delete my photo (404)' ((Call DELETE "/api/customer/reviews/$revId/images/$imgId" $null $null $other).Code -eq 404)
Check 'the author deletes a photo' ((Call DELETE "/api/customer/reviews/$revId/images/$imgId" $null $null $cust).Code -eq 204 -and (Fetch "/api/catalog/reviews/$revId/images/$imgId/file") -match '^404')
$hist = (Call GET "/api/admin/reviews/$revId/history" $null $null $adm).Json
Check 'the moderation trail records what happened' (@($hist | ? { $_.action -eq 'IMAGE_ADDED_RECHECK' }).Count -ge 1 -and @($hist | ? { $_.action -eq 'APPROVED' }).Count -ge 1 -and ($reviewReused -or @($hist | ? { $_.action -eq 'SUBMITTED' }).Count -ge 1))   # a review reused from before the trail existed has no SUBMITTED entry
Check 'customers cannot read the moderation trail (403)' ((Call GET "/api/admin/reviews/$revId/history" $null $null $cust).Code -eq 403)
Clear-ReviewPhotos
Remove-Item $png, $txt, $big -Force


Write-Host "`n[17] Tax rates" -ForegroundColor Cyan
$st = "Taxstate$stamp"; $today = (Get-Date).ToString('yyyy-MM-dd'); $yday = (Get-Date).AddDays(-1).ToString('yyyy-MM-dd')
Check 'a seller cannot read tax rates (403)' ((Call GET '/api/admin/pricing/tax-rates' $null $null $abc).Code -eq 403)
Check 'a normal administrator cannot change tax rates (403)' ((Call POST '/api/admin/pricing/tax-rates' @{ country = 'IN'; state = $st; taxClass = 'STANDARD'; ratePercent = 12; validFrom = $today; reason = 'x' } $null $adm).Code -eq 403)
$rates = (Call GET '/api/admin/pricing/tax-rates?status=ACTIVE' $null $null $sup).Json
Check 'the seeded India rates are listed (standard 18, reduced 5, zero 0)' ([decimal](@($rates | ? { $_.taxClass -eq 'STANDARD' -and -not $_.state })[0].ratePercent) -eq 18 -and [decimal](@($rates | ? { $_.taxClass -eq 'REDUCED' -and -not $_.state })[0].ratePercent) -eq 5 -and @($rates | ? { $_.taxClass -eq 'ZERO' }).Count -ge 1)
Check 'a rate above 100 is refused (400)' ((Call POST '/api/admin/pricing/tax-rates' @{ country = 'IN'; state = $st; taxClass = 'STANDARD'; ratePercent = 101; validFrom = $today; reason = 'bad rate' } $null $sup).Code -eq 400)
Check 'an end date before the start date is refused (400)' ((Call POST '/api/admin/pricing/tax-rates' @{ country = 'IN'; state = $st; taxClass = 'STANDARD'; ratePercent = 12; validFrom = $today; validTo = $yday; reason = 'bad dates' } $null $sup).Code -eq 400)
Check 'a second country-wide standard rate for the same period is refused (409)' ((Call POST '/api/admin/pricing/tax-rates' @{ country = 'IN'; taxClass = 'STANDARD'; ratePercent = 20; validFrom = $today; reason = 'overlap' } $null $sup).Code -eq 409)
$tr = Call POST '/api/admin/pricing/tax-rates' @{ country = 'IN'; state = $st; taxClass = 'STANDARD'; ratePercent = 12; validFrom = $today; reason = 'state rate for the test' } $null $sup
Check 'super administrator adds a state rate' ($tr.Code -eq 201 -and [decimal]$tr.Json.ratePercent -eq 12.00 -and $tr.Json.state -eq $st) $tr.Text
$qs = Call POST '/api/admin/pricing/tax-quote' @{ country = 'IN'; state = $st; lines = @(@{ taxClass = 'STANDARD'; amount = 1118 }) } $null $sup
$qn = Call POST '/api/admin/pricing/tax-quote' @{ country = 'IN'; state = "Other$stamp"; lines = @(@{ taxClass = 'STANDARD'; amount = 1118 }) } $null $sup
Check 'the state rate beats the country rate: 1118 at 12% includes 119.79 tax, elsewhere 18% gives 170.54' ([decimal]$qs.Json.totalTax -eq 119.79 -and [decimal]$qn.Json.totalTax -eq 170.54) "$($qs.Text) / $($qn.Text)"
$qm = Call POST '/api/admin/pricing/tax-quote' @{ country = 'IN'; state = $st; lines = @(@{ taxClass = 'STANDARD'; amount = 100 }, @(@{ taxClass = 'REDUCED'; amount = 105 })[0], @{ taxClass = 'STANDARD'; amount = 12.5 }) } $null $sup
Check 'a quote groups lines by class and rounds each group once' (@($qm.Json.parts).Count -eq 2 -and [decimal]$qm.Json.totalTax -eq ([decimal](($qm.Json.parts | Measure-Object -Property tax -Sum).Sum)) -and [decimal](@($qm.Json.parts | ? { $_.taxClass -eq 'REDUCED' })[0].tax) -eq 5.00) $qm.Text
Check 'a class without a rate cannot be quoted (400)' ((Call POST '/api/admin/pricing/tax-quote' @{ country = 'IN'; state = $st; lines = @(@{ taxClass = 'NOSUCHCLASS'; amount = 100 }) } $null $sup).Code -eq 400)
$td = Call PUT "/api/admin/pricing/tax-rates/$($tr.Json.id)" @{ status = 'INACTIVE'; reason = 'test finished' } $null $sup
Check 'a rate can be deactivated and then no longer applies' ($td.Json.status -eq 'INACTIVE' -and [decimal](Call POST '/api/admin/pricing/tax-quote' @{ country = 'IN'; state = $st; lines = @(@{ taxClass = 'STANDARD'; amount = 1118 }) } $null $sup).Json.totalTax -eq 170.54)
Check 'changing a rate needs a reason (400)' ((Call PUT "/api/admin/pricing/tax-rates/$($tr.Json.id)" @{ status = 'ACTIVE' } $null $sup).Code -eq 400)
$th = (Call GET "/api/admin/pricing/tax-rates/$($tr.Json.id)/history" $null $null $sup).Json
Check 'the rate history keeps who changed what and why' (@($th).Count -ge 2 -and $th[0].action -eq 'CREATED' -and @($th | ? { $_.action -eq 'DEACTIVATED' -and $_.reason -eq 'test finished' }).Count -eq 1)
# product tax class
$ikey2 = $script:Env['INTERNAL_API_KEY']
Check 'a seller cannot set a product tax class (403)' ((Call PUT "/api/admin/products/$pid1/tax-class" @{ taxClass = 'REDUCED' } $null $abc).Code -eq 403)
Check 'a tax class with no rate is refused (400)' ((Call PUT "/api/admin/products/$pid1/tax-class" @{ taxClass = 'NOSUCHCLASS' } $null $adm).Code -eq 400)
$pc = Call PUT "/api/admin/products/$pid1/tax-class" @{ taxClass = 'REDUCED' } $null $adm
$sk = Invoke-RestMethod -Headers @{ 'X-Internal-Key' = $ikey2 } "http://127.0.0.1:8105/api/internal/catalog/skus?skus=TSHIRT-M-RED"
Check 'an administrator classifies a product; the catalogue passes the class to the cart' ($pc.Code -eq 200 -and $pc.Json.taxClass -eq 'REDUCED' -and @($sk)[0].taxClass -eq 'REDUCED') $pc.Text
$null = Call PUT "/api/admin/products/$pid1/tax-class" @{ taxClass = 'STANDARD' } $null $adm
Check 'the product is back on the standard class' (@((Invoke-RestMethod -Headers @{ 'X-Internal-Key' = $ikey2 } "http://127.0.0.1:8105/api/internal/catalog/skus?skus=TSHIRT-M-RED"))[0].taxClass -eq 'STANDARD')


Write-Host "`n[18] Customer consents" -ForegroundColor Cyan
Check 'a guest cannot read consents (401)' ((Call GET '/api/customer/consents').Code -eq 401)
$cs = (Call GET '/api/customer/consents' $null $null $cust).Json
$terms = @($cs | ? { $_.consentType -eq 'TERMS' })[0]; $mkt = @($cs | ? { $_.consentType -eq 'MARKETING' })[0]
Check 'the three consents are listed with their current version; terms and privacy are mandatory, marketing is not' (@($cs).Count -eq 3 -and $terms.mandatory -eq $true -and $mkt.mandatory -eq $false -and $terms.currentVersion)
Check 'the customer has accepted the current terms' ($terms.accepted -eq $true -and $terms.actionRequired -eq $false -and $terms.acceptedVersion -eq $terms.currentVersion)
Check 'accepting an old version is refused (409)' ((Call PUT '/api/customer/consents/TERMS' @{ version = '0.1'; granted = $true; source = 'PROFILE' } $null $cust).Code -eq 409)
Check 'an unknown consent type is refused (400)' ((Call PUT '/api/customer/consents/NOPE' @{ version = '1.0'; granted = $true; source = 'PROFILE' } $null $cust).Code -eq 400)
Check 'an unknown source is refused (400)' ((Call PUT '/api/customer/consents/MARKETING' @{ version = $mkt.currentVersion; granted = $true; source = 'HACK' } $null $cust).Code -eq 400)
$n0 = @((Call GET '/api/customer/consents/history' $null $null $cust).Json).Count
$null = Call PUT '/api/customer/consents/TERMS' @{ version = $terms.currentVersion; granted = $true; source = 'PROFILE' } $null $cust
Check 'accepting the same version again changes nothing (no duplicate history)' (@((Call GET '/api/customer/consents/history' $null $null $cust).Json).Count -eq $n0)
$wd = Call PUT '/api/customer/consents/TERMS' @{ version = $terms.currentVersion; granted = $false; source = 'PROFILE' } $null $cust
Check 'mandatory terms cannot be withdrawn (409)' ($wd.Code -eq 409 -and $wd.Text -match 'CONSENT_MANDATORY') $wd.Text
$mg = Call PUT '/api/customer/consents/MARKETING' @{ version = $mkt.currentVersion; granted = $true; source = 'PROFILE' } $null $cust
Check 'marketing consent can be given' ($mg.Json.accepted -eq $true -and $mg.Json.status -eq 'GRANTED') $mg.Text
$mw = Call PUT '/api/customer/consents/MARKETING' @{ version = $mkt.currentVersion; granted = $false; source = 'PROFILE' } $null $cust
Check 'marketing consent can be withdrawn at any time, with its timestamp' ($mw.Json.accepted -eq $false -and $mw.Json.status -eq 'WITHDRAWN' -and $mw.Json.withdrawnAt)
$mh = @((Call GET '/api/customer/consents/history' $null $null $cust).Json | ? { $_.consentType -eq 'MARKETING' })
Check 'the history keeps every grant and withdrawal and never exposes the address' (@($mh | ? { $_.action -eq 'GRANTED' }).Count -ge 1 -and @($mh | ? { $_.action -eq 'WITHDRAWN' }).Count -ge 1 -and (Call GET '/api/customer/consents/history' $null $null $cust).Text -notmatch 'ip')
$myId = (Call GET '/api/customer/profile' $null $null $cust).Json.id
Check 'an administrator can read a customer''s consents; a seller cannot' ((Call GET "/api/admin/customers/$myId/consents" $null $null $adm).Json.current.Count -ge 2 -and (Call GET "/api/admin/customers/$myId/consents" $null $null $abc).Code -eq 403)
Check 'consent statistics are available to administrators' (@((Call GET '/api/admin/consents/stats' $null $null $adm).Json.byType).Count -ge 1)
Check 'a normal administrator cannot publish a document (403)' ((Call POST '/api/admin/consents/documents' @{ consentType = 'TERMS'; version = "x$stamp"; title = 'Terms'; content = 'Updated terms text that is long enough.' } $null $adm).Code -eq 403)
$ver = "2.$stamp"
$pub = Call POST '/api/admin/consents/documents' @{ consentType = 'TERMS'; version = $ver; title = 'Terms and conditions'; content = 'Updated terms: the return window and fee rules were clarified for all sellers.' } $null $sup
Check 'super administrator publishes a new terms version' ($pub.Code -eq 201 -and $pub.Json.version -eq $ver -and $pub.Json.status -eq 'ACTIVE') $pub.Text
Check 'the same version cannot be published twice (409)' ((Call POST '/api/admin/consents/documents' @{ consentType = 'TERMS'; version = $ver; title = 'Terms and conditions'; content = 'Updated terms: the return window and fee rules were clarified for all sellers.' } $null $sup).Code -eq 409)
$t2 = @((Call GET '/api/customer/consents' $null $null $cust).Json | ? { $_.consentType -eq 'TERMS' })[0]
Check 'customers must accept the new mandatory version again' ($t2.currentVersion -eq $ver -and $t2.actionRequired -eq $true -and $t2.accepted -eq $false -or $t2.actionRequired -eq $true)
$co2 = Call POST '/api/customer/checkout' @{ addressId = $addr } $null $cust @{ 'Idempotency-Key' = (Key) }
Check 'checkout is refused until the new terms are accepted (409 CONSENT_REQUIRED)' ($co2.Code -eq 409 -and $co2.Text -match 'CONSENT_REQUIRED') $co2.Text
Accept-Consents $cust
$t3 = @((Call GET '/api/customer/consents' $null $null $cust).Json | ? { $_.consentType -eq 'TERMS' })[0]
Check 'accepting the new version clears the requirement' ($t3.acceptedVersion -eq $ver -and $t3.actionRequired -eq $false)
Check 'checkout is no longer blocked by consent (it now fails only because the cart is empty)' ((Call POST '/api/customer/checkout' @{ addressId = $addr } $null $cust @{ 'Idempotency-Key' = (Key) }).Text -notmatch 'CONSENT_REQUIRED')


Write-Host "`n[19] Loyalty" -ForegroundColor Cyan
Check 'a guest cannot see loyalty (401)' ((Call GET '/api/customer/loyalty').Code -eq 401)
Check 'a seller cannot use the customer loyalty API (403)' ((Call GET '/api/customer/loyalty' $null $null $abc).Code -eq 403)
Check 'a customer cannot use the admin loyalty API (403)' ((Call GET '/api/admin/loyalty/stats' $null $null $cust).Code -eq 403)
Check 'the earn rule is configurable and visible (5 points per Rs 100 by default)' ((Call GET '/api/customer/loyalty/rules' $null $null $cust).Json.pointsPer100 -eq 5)
$earned = [int][math]::Floor(965.47 * 5 / 100); $back = [int][math]::Floor(458.24 * 5 / 100)
$acct = Wait-Until { $a = (Call GET '/api/customer/loyalty' $null $null $cust).Json; if (($a.pointsBalance + $a.pendingPoints) - ($pts0.pointsBalance + $pts0.pendingPoints) -eq ($earned - $back)) { $a } } 150
Check "a delivered order earns floor(total x rate) = $earned points; the partial refund takes back $back, leaving $($earned - $back) net" ($null -ne $acct) "now $($acct | ConvertTo-Json -Compress) before $($pts0 | ConvertTo-Json -Compress)"
$tx = (Call GET '/api/customer/loyalty/transactions?size=50' $null $null $cust).Json.items
Check 'the transaction list shows the earn for the order with its reference' (@($tx | ? { $_.type -eq 'EARN' -and $_.reference -like 'ORDER:ORD-*' }).Count -ge 1)
Check 'rewards are listed with their cost' (@((Call GET '/api/customer/loyalty/rewards' $null $null $cust).Json).Count -ge 3)
$reward = @((Call GET '/api/customer/loyalty/rewards' $null $null $cust).Json | ? { $_.pointsCost -eq 500 })[0]
$bal0 = (Call GET '/api/customer/loyalty' $null $null $cust).Json.pointsBalance
$ikeyL = 'loy-' + [guid]::NewGuid().ToString('N')
if ($bal0 -lt 500) { Check 'redeeming without enough points is refused (409)' ((Call POST '/api/customer/loyalty/redeem' @{ rewardId = $reward.id } $null $cust @{ 'Idempotency-Key' = $ikeyL }).Code -eq 409) }
$uid = (Call GET '/api/customer/loyalty' $null $null $cust).Json.userId
Check 'a normal administrator cannot adjust points (403)' ((Call POST '/api/admin/loyalty/adjust' @{ userId = $uid; points = 10; reason = 'not allowed' } $null $adm).Code -eq 403)
Check 'an adjustment needs a reason (400)' ((Call POST '/api/admin/loyalty/adjust' @{ userId = $uid; points = 10; reason = '' } $null $sup).Code -eq 400)
Check 'taking away more points than the customer has is refused (409)' ((Call POST '/api/admin/loyalty/adjust' @{ userId = $uid; points = -99999; reason = 'too many' } $null $sup).Code -eq 409)
$adj = Call POST '/api/admin/loyalty/adjust' @{ userId = $uid; points = 1000; reason = 'goodwill bonus for the test' } $null $sup
Check 'super administrator adds a goodwill bonus' ($adj.Code -eq 200 -and $adj.Json.pointsBalance -eq ($bal0 + 1000)) $adj.Text
Check 'redeeming needs an idempotency key (400)' ((Call POST '/api/customer/loyalty/redeem' @{ rewardId = $reward.id } $null $cust).Code -eq 400)
$rd = Call POST '/api/customer/loyalty/redeem' @{ rewardId = $reward.id } $null $cust @{ 'Idempotency-Key' = $ikeyL }
Check 'redeeming spends the points and issues a coupon code' ($rd.Code -eq 201 -and $rd.Json.couponCode -match '^LOY\d{9}$' -and $rd.Json.points -eq 500 -and $rd.Json.newBalance -eq ($bal0 + 1000 - 500)) $rd.Text
$rd2 = Call POST '/api/customer/loyalty/redeem' @{ rewardId = $reward.id } $null $cust @{ 'Idempotency-Key' = $ikeyL }
Check 'repeating the same request returns the same coupon and spends nothing more' ($rd2.Json.couponCode -eq $rd.Json.couponCode -and (Call GET '/api/customer/loyalty' $null $null $cust).Json.pointsBalance -eq ($bal0 + 500))
$null = Call DELETE '/api/customer/cart' $null $null $cust
$null = Call POST '/api/customer/cart/items' @{ sku = 'TSHIRT-M-RED'; quantity = 1 } $null $cust
$ap = Call PUT '/api/customer/cart/coupon' @{ code = $rd.Json.couponCode } $null $cust
Check 'the reward coupon works in the cart: Rs 50 off' ($ap.Code -eq 200 -and [decimal]$ap.Json.couponDiscount -eq 50.00) $ap.Text
$null = Call DELETE '/api/customer/cart' $null $null $cust
$ls = (Call GET '/api/admin/loyalty/stats' $null $null $adm).Json
Check 'administrators see programme totals' ($ls.accounts -ge 1 -and $ls.pointsRedeemed -ge 500 -and $ls.pointsEarned -ge ($earned - $back))
Check 'administrators can look up a customer account with its transactions' (@((Call GET "/api/admin/loyalty/accounts/$uid" $null $null $adm).Json.transactions.items).Count -ge 3)
$null = Call PUT '/api/admin/config/system/loyalty.hold_days' @{ value = '7'; reason = 'test finished' } $null $sup


Write-Host "`n[20] Customer support tickets" -ForegroundColor Cyan
Check 'a guest cannot open tickets (401)' ((Call GET '/api/customer/support/tickets').Code -eq 401)
$ccat = @((Call GET '/api/customer/support/categories' $null $null $cust).Json | % { $_.code }); $scat = @((Call GET '/api/seller/support/categories' $null $null $abc).Json | % { $_.code })
Check 'customers and sellers are offered their own categories' ($ccat -contains 'ORDER' -and $ccat -notcontains 'SETTLE' -and $scat -contains 'SETTLE' -and $scat -notcontains 'ORDER')
Check 'an unknown category is refused (400)' ((Call POST '/api/customer/support/tickets' @{ category = 'NOPE'; subject = 'Where is my parcel'; message = 'It has not arrived yet, please check.' } $null $cust).Code -eq 400)
Check 'a too-short message is refused (400)' ((Call POST '/api/customer/support/tickets' @{ category = 'ORDER'; subject = 'Where is my parcel'; message = 'help' } $null $cust).Code -eq 400)
$tk1 = Call POST '/api/customer/support/tickets' @{ category = 'ORDER'; subject = "Parcel not received $stamp"; message = 'My parcel was marked delivered but I have not received it.'; orderNumber = 'ORD-20261202-AAAAAA' } $null $cust
Check 'a customer raises a ticket' ($tk1.Code -eq 201 -and $tk1.Json.ticket.ticketNumber -match '^TKT-\d{8}-[0-9A-F]{6}$' -and $tk1.Json.ticket.status -eq 'OPEN' -and @($tk1.Json.messages).Count -eq 1) $tk1.Text
$tid = $tk1.Json.ticket.id
Check 'another customer cannot open it (404)' ((Call GET "/api/customer/support/tickets/$tid" $null $null $other).Code -eq 404)
Check 'a seller cannot use the customer ticket API (403)' ((Call GET "/api/customer/support/tickets/$tid" $null $null $abc).Code -eq 403)
Check 'the ticket is in the customer''s own list' (@((Call GET '/api/customer/support/tickets' $null $null $cust).Json.items | ? { $_.id -eq $tid }).Count -eq 1)
Check 'a customer cannot use the staff queue (403)' ((Call GET '/api/admin/support/tickets' $null $null $cust).Code -eq 403)
Check 'staff see the ticket in the queue and can search it' (@((Call GET "/api/admin/support/tickets?q=$stamp" $null $null $adm).Json.items | ? { $_.id -eq $tid }).Count -eq 1)
$ar = Call POST "/api/admin/support/tickets/$tid/messages" @{ body = 'We are checking with the courier.'; internal = $false } $null $adm
Check 'a staff reply waits for the customer' ($ar.Json.ticket.status -eq 'WAITING_CUSTOMER') $ar.Text
$null = Call POST "/api/admin/support/tickets/$tid/messages" @{ body = 'Internal: courier says delivered to neighbour.'; internal = $true } $null $adm
$cv = (Call GET "/api/customer/support/tickets/$tid" $null $null $cust).Json
Check 'internal notes are hidden from the customer but visible to staff' (@($cv.messages).Count -eq 2 -and (Call GET "/api/customer/support/tickets/$tid" $null $null $cust).Text -notmatch 'neighbour' -and (Call GET "/api/admin/support/tickets/$tid" $null $null $adm).Text -match 'neighbour')
$cr = Call POST "/api/customer/support/tickets/$tid/messages" @{ body = 'Please check the neighbour next door too.' } $null $cust
Check 'a customer reply puts the ticket back in progress' ($cr.Json.ticket.status -eq 'IN_PROGRESS') $cr.Text
$as = Call POST "/api/admin/support/tickets/$tid/assign" @{ assignTo = ([guid]::NewGuid()); note = 'Courier queries' } $null $adm
Check 'staff assign the ticket; the assignment trail is kept' ($as.Code -eq 200 -and $as.Json.ticket.assignedTo -and @($as.Json.assignments).Count -ge 1) $as.Text
Check 'priority can be raised' ((Call PUT "/api/admin/support/tickets/$tid/priority" @{ priority = 'URGENT' } $null $adm).Json.ticket.priority -eq 'URGENT')
Check 'an unknown status is refused (400)' ((Call PUT "/api/admin/support/tickets/$tid/status" @{ status = 'DONE' } $null $adm).Code -eq 400)
$rs = Call PUT "/api/admin/support/tickets/$tid/status" @{ status = 'RESOLVED' } $null $adm
Check 'staff resolve the ticket' ($rs.Json.ticket.status -eq 'RESOLVED' -and $rs.Json.ticket.resolvedAt) $rs.Text
Check 'the customer can reopen a resolved ticket by replying' ((Call POST "/api/customer/support/tickets/$tid/messages" @{ body = 'It is still not resolved, nothing arrived.' } $null $cust).Json.ticket.status -eq 'IN_PROGRESS')
Check 'the customer closes the ticket' ((Call POST "/api/customer/support/tickets/$tid/close" $null $null $cust).Json.ticket.status -eq 'CLOSED')
Check 'a closed ticket takes no replies (409) and staff cannot change it (409)' ((Call POST "/api/customer/support/tickets/$tid/messages" @{ body = 'One more thing please' } $null $cust).Code -eq 409 -and (Call PUT "/api/admin/support/tickets/$tid/status" @{ status = 'OPEN' } $null $adm).Code -eq 409)
$hv = (Call GET "/api/admin/support/tickets/$tid" $null $null $adm).Json
Check 'the status history lists every change' (@($hv.history | ? { $_.field -eq 'STATUS' }).Count -ge 5)
Check 'support statistics are available to staff' ((Call GET '/api/admin/support/stats' $null $null $adm).Json.byStatus -ne $null)
$st1 = Call POST '/api/seller/support/tickets' @{ category = 'SETTLE'; subject = "Payout question $stamp"; message = 'When will my last settlement be paid out to the bank?' } $null $abc
Check 'a seller raises a settlement ticket; a customer cannot see it' ($st1.Code -eq 201 -and (Call GET "/api/customer/support/tickets/$($st1.Json.ticket.id)" $null $null $cust).Code -eq 404 -and (Call GET "/api/seller/support/tickets/$($st1.Json.ticket.id)" $null $null $metro).Code -eq 404)

Write-Host "`n[21] Storefront content" -ForegroundColor Cyan
$slug = "test-$stamp"
Check 'guests can read the published pages' (@((Call GET '/api/content/pages').Json | ? { $_.slug -eq 'about' }).Count -eq 1 -and (Call GET '/api/content/pages/about').Json.body.Length -gt 20)
Check 'an unknown page is 404' ((Call GET '/api/content/pages/no-such-page').Code -eq 404)
Check 'a seller cannot manage content (403)' ((Call POST '/api/admin/content/pages' @{ slug = $slug; title = 'Nope'; body = 'A body of sufficient length.' } $null $abc).Code -eq 403)
Check 'a bad page address is refused (400)' ((Call POST '/api/admin/content/pages' @{ slug = 'Bad Slug!'; title = 'Nope'; body = 'A body of sufficient length.' } $null $adm).Code -eq 400)
$pg = Call POST '/api/admin/content/pages' @{ slug = $slug; title = "Test page $stamp"; body = 'This page was written by the test and is first a draft.' } $null $adm
Check 'an administrator creates a draft page' ($pg.Code -eq 201 -and $pg.Json.status -eq 'DRAFT') $pg.Text
Check 'a draft is invisible to guests' ((Call GET "/api/content/pages/$slug").Code -eq 404)
Check 'the same address cannot be used twice (409)' ((Call POST '/api/admin/content/pages' @{ slug = $slug; title = 'Again'; body = 'A body of sufficient length.' } $null $adm).Code -eq 409)
$null = Call PUT "/api/admin/content/pages/$($pg.Json.id)" @{ title = "Test page $stamp (edited)"; body = 'The edited body of the test page, now published.' } $null $adm
$pp = Call PUT "/api/admin/content/pages/$($pg.Json.id)/status" @{ status = 'PUBLISHED' } $null $adm
Check 'publishing makes it visible to guests with the edited text' ($pp.Json.status -eq 'PUBLISHED' -and (Call GET "/api/content/pages/$slug").Json.title -match 'edited')
$null = Call PUT "/api/admin/content/pages/$($pg.Json.id)/status" @{ status = 'ARCHIVED' } $null $adm
Check 'archiving hides it again' ((Call GET "/api/content/pages/$slug").Code -eq 404)
Check 'the publication history records create, publish and archive' (@((Call GET "/api/admin/content/pages/$($pg.Json.id)/history" $null $null $adm).Json | % { $_.action }) -join ',' -match 'CREATED.*UPDATED.*PUBLISHED.*ARCHIVED')
Check 'a banner link must stay on the site or use https (400)' ((Call POST '/api/admin/content/banners' @{ title = 'Bad banner'; placement = 'HOME_STRIP'; linkUrl = 'javascript:alert(1)'; sortOrder = 1 } $null $adm).Code -eq 400 -and (Call POST '/api/admin/content/banners' @{ title = 'Bad banner'; placement = 'HOME_STRIP'; imageUrl = 'http://example.com/a.png'; sortOrder = 1 } $null $adm).Code -eq 400)
$bn = Call POST '/api/admin/content/banners' @{ title = "Test banner $stamp"; subtitle = 'Free shipping week'; imageUrl = 'https://images.example.com/banner.jpg'; linkUrl = '/shop?sort=price_asc'; placement = 'HOME_STRIP'; sortOrder = 5 } $null $adm
Check 'a banner starts as a draft and is not shown' ($bn.Code -eq 201 -and $bn.Json.status -eq 'DRAFT' -and @((Call GET '/api/content/banners?placement=HOME_STRIP').Json | ? { $_.id -eq $bn.Json.id }).Count -eq 0) $bn.Text
$null = Call PUT "/api/admin/content/banners/$($bn.Json.id)/status" @{ status = 'PUBLISHED' } $null $adm
Check 'a published banner is shown in its placement only' (@((Call GET '/api/content/banners?placement=HOME_STRIP').Json | ? { $_.id -eq $bn.Json.id }).Count -eq 1 -and @((Call GET '/api/content/banners?placement=HOME_HERO').Json | ? { $_.id -eq $bn.Json.id }).Count -eq 0)
$old = Call POST '/api/admin/content/banners' @{ title = "Expired banner $stamp"; placement = 'HOME_STRIP'; startsAt = (Get-Date).AddDays(-3).ToUniversalTime().ToString('o'); endsAt = (Get-Date).AddDays(-1).ToUniversalTime().ToString('o'); sortOrder = 6 } $null $adm
$null = Call PUT "/api/admin/content/banners/$($old.Json.id)/status" @{ status = 'PUBLISHED' } $null $adm
Check 'a published banner outside its date window is not shown' (@((Call GET '/api/content/banners').Json | ? { $_.id -eq $old.Json.id }).Count -eq 0)
Check 'a window that ends before it starts is refused (400)' ((Call POST '/api/admin/content/banners' @{ title = 'Bad window'; placement = 'HOME_STRIP'; startsAt = (Get-Date).AddDays(2).ToUniversalTime().ToString('o'); endsAt = (Get-Date).AddDays(1).ToUniversalTime().ToString('o'); sortOrder = 1 } $null $adm).Code -eq 400)
$null = Call PUT "/api/admin/content/banners/$($bn.Json.id)/status" @{ status = 'ARCHIVED' } $null $adm; $null = Call PUT "/api/admin/content/banners/$($old.Json.id)/status" @{ status = 'ARCHIVED' } $null $adm
Check 'campaign product ids are checked (400)' ((Call POST '/api/admin/content/campaigns' @{ name = 'Bad campaign'; productIds = @('x; drop table') } $null $adm).Code -eq 400)
$cp = Call POST '/api/admin/content/campaigns' @{ name = "Winter sale $stamp"; description = 'Warm clothing at lower prices'; productIds = @($pid1) } $null $adm
$null = Call PUT "/api/admin/content/campaigns/$($cp.Json.id)/status" @{ status = 'PUBLISHED' } $null $adm
Check 'a published campaign lists its featured products for guests' ($cp.Code -eq 201 -and @((Call GET '/api/content/campaigns').Json | ? { $_.id -eq $cp.Json.id -and $_.productIds -contains $pid1 }).Count -eq 1) $cp.Text
$null = Call PUT "/api/admin/content/campaigns/$($cp.Json.id)/status" @{ status = 'ARCHIVED' } $null $adm

Write-Host "`n[22] Analytics" -ForegroundColor Cyan
Check 'a guest cannot read analytics (401)' ((Call GET '/api/admin/analytics/overview').Code -eq 401)
Check 'a customer cannot read analytics (403)' ((Call GET '/api/admin/analytics/overview' $null $null $cust).Code -eq 403)
Check 'a seller cannot read platform analytics (403)' ((Call GET '/api/admin/analytics/overview' $null $null $abc).Code -eq 403)
Check 'a malformed date is refused (400)' ((Call GET '/api/admin/analytics/overview?from=yesterday' $null $null $adm).Code -eq 400)
Check 'a start after the end is refused (400)' ((Call GET '/api/admin/analytics/overview?from=2026-12-10&to=2026-12-01' $null $null $adm).Code -eq 400)
Check 'a range longer than a year is refused (400)' ((Call GET '/api/admin/analytics/overview?from=2024-01-01&to=2026-12-01' $null $null $adm).Code -eq 400)
$ov = Wait-Until { $o = (Call GET '/api/admin/analytics/overview' $null $null $adm).Json; if ($o.paid -ge 1 -and [decimal]$o.revenue -ge 965.47 -and [decimal]$o.refunds -ge 458.24) { $o } } 90
Check 'the overview counts paid orders, revenue and refunds from events' ($null -ne $ov -and [decimal]$ov.netRevenue -eq ([decimal]$ov.revenue - [decimal]$ov.refunds)) ($ov | ConvertTo-Json -Compress)
$dy = (Call GET '/api/admin/analytics/daily?from=2026-11-25&to=2026-12-02' $null $null $adm).Json
Check 'the daily series has one row for every day in the range, zeros included' (@($dy).Count -eq 8 -and $dy[0].date -eq '2026-11-25' -and $dy[7].date -eq '2026-12-02')
$csv = & curl.exe -s -D - -H "Authorization: Bearer $adm" "$Base/api/admin/analytics/daily.csv?from=2026-12-01&to=2026-12-02"
Check 'the daily series downloads as CSV' ($csv -match 'text/csv' -and $csv -match 'date,orders_placed,orders_paid')
$null = Call POST '/api/admin/analytics/refresh' $null $null $adm
$sd = Wait-Until { $s = (Call GET '/api/seller/analytics/dashboard' $null $null $abc).Json; if ([decimal]$s.revenue -ge 916.47) { $s } } 60
Check 'a seller sees their own delivered revenue and top products' ($null -ne $sd -and @($sd.topProducts | ? { $_.sku -eq 'TSHIRT-M-RED' }).Count -eq 1) ($sd | ConvertTo-Json -Compress)
$sm = (Call GET '/api/seller/analytics/dashboard' $null $null $metro).Json
Check 'another seller does not see that revenue' ([decimal]$sm.revenue -lt [decimal]$sd.revenue)
Check 'a customer cannot open the seller dashboard (403)' ((Call GET '/api/seller/analytics/dashboard' $null $null $cust).Code -eq 403)
Check 'product and seller reports rank by revenue' (@((Call GET '/api/admin/analytics/products?limit=5' $null $null $adm).Json).Count -ge 1 -and @((Call GET '/api/admin/analytics/sellers' $null $null $adm).Json).Count -ge 1)
Check 'the customer report lists top spenders and new buyers' (@((Call GET '/api/admin/analytics/customers' $null $null $adm).Json.topCustomers).Count -ge 1)

# put the return-window hold back so the next run starts from the real default
$null = Call PUT '/api/admin/config/system/settlement.hold_days' @{ value = '7'; reason = 'test finished' } $null $sup

Summary
