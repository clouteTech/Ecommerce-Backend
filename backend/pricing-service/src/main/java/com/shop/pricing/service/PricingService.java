package com.shop.pricing.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.pricing.domain.Entities.*;
import com.shop.pricing.domain.repo.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;

/** Pricing maths. All money is BigDecimal with scale 2 and HALF_UP rounding; no floating point anywhere. */
@Service
public class PricingService {
    static final BigDecimal HUNDRED = new BigDecimal("100");
    private final PriceHistoryRepository history; private final PromotionRepository promotions; private final CouponRepository coupons; private final RedemptionRepository redemptions;
    private final InternalClient authz;

    public PricingService(PriceHistoryRepository history, PromotionRepository promotions, CouponRepository coupons, RedemptionRepository redemptions, @Qualifier("authzClient") InternalClient authz) {
        this.history = history; this.promotions = promotions; this.coupons = coupons; this.redemptions = redemptions; this.authz = authz;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    void require(AuthUser u, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }

    static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }

    public record QuoteLine(String sku, String productId, String categoryId, String sellerId, BigDecimal unitPrice, int quantity) {}
    public record PricedLine(String sku, BigDecimal unitPrice, BigDecimal promoDiscountPerUnit, String promotionId, String promotionName, int quantity, BigDecimal lineAfterPromotion, BigDecimal couponShare, BigDecimal lineTotal) {}
    public record Quote(List<PricedLine> lines, BigDecimal subtotal, BigDecimal promotionDiscount, BigDecimal couponDiscount, BigDecimal total, String couponCode) {}

    // ---- promotions --------------------------------------------------------------------------------------------------------------
    boolean matches(Promotion p, QuoteLine l) {
        return switch (p.getScopeType()) {
            case "ALL" -> true;
            case "CATEGORY" -> p.getScopeValue().equals(l.categoryId());
            case "SELLER" -> p.getScopeValue().equals(l.sellerId());
            case "PRODUCT" -> p.getScopeValue().equals(l.productId());
            default -> false;
        };
    }

    BigDecimal perUnit(Promotion p, BigDecimal unit) {
        BigDecimal d = "PERCENT".equals(p.getDiscountType()) ? unit.multiply(p.getDiscountValue()).divide(HUNDRED, 2, RoundingMode.HALF_UP) : p.getDiscountValue();
        BigDecimal cap = unit.subtract(new BigDecimal("0.01")).max(BigDecimal.ZERO); // never price an item at zero or below
        return money(d.min(cap));
    }

    // ---- quote -----------------------------------------------------------------------------------------------------------------------
    public Quote quote(UUID userId, String couponCode, List<QuoteLine> in) {
        if (in == null || in.isEmpty()) throw ApiException.badRequest("NO_LINES", "Nothing to price");
        Instant now = Instant.now(); List<Promotion> active = promotions.findByStatusAndStartsAtLessThanEqualAndEndsAtGreaterThan("ACTIVE", now, now);
        List<PricedLine> priced = new ArrayList<>(); BigDecimal subtotal = BigDecimal.ZERO, promoTotal = BigDecimal.ZERO;
        for (QuoteLine l : in) {
            if (l.quantity() <= 0 || l.unitPrice() == null || l.unitPrice().signum() <= 0) throw ApiException.badRequest("INVALID_LINE", "Invalid quantity or price for " + l.sku());
            BigDecimal unit = money(l.unitPrice()); Promotion best = null; BigDecimal bestD = BigDecimal.ZERO;
            for (Promotion p : active) if (matches(p, l)) { BigDecimal d = perUnit(p, unit); if (d.compareTo(bestD) > 0) { best = p; bestD = d; } }
            BigDecimal after = money(unit.subtract(bestD).multiply(BigDecimal.valueOf(l.quantity())));
            subtotal = subtotal.add(unit.multiply(BigDecimal.valueOf(l.quantity()))); promoTotal = promoTotal.add(bestD.multiply(BigDecimal.valueOf(l.quantity())));
            priced.add(new PricedLine(l.sku(), unit, bestD, best == null ? null : best.getId().toString(), best == null ? null : best.getName(), l.quantity(), after, BigDecimal.ZERO, after));
        }
        BigDecimal afterPromo = priced.stream().map(PricedLine::lineAfterPromotion).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal couponTotal = BigDecimal.ZERO; String code = null;
        if (couponCode != null && !couponCode.isBlank()) {
            Coupon c = validate(couponCode.trim(), userId, afterPromo, in, priced);
            code = c.getCode();
            List<Integer> eligible = new ArrayList<>(); BigDecimal eligibleSum = BigDecimal.ZERO;
            for (int i = 0; i < in.size(); i++) if (eligible(c, in.get(i))) { eligible.add(i); eligibleSum = eligibleSum.add(priced.get(i).lineAfterPromotion()); }
            BigDecimal raw = "PERCENT".equals(c.getDiscountType()) ? eligibleSum.multiply(c.getDiscountValue()).divide(HUNDRED, 2, RoundingMode.HALF_UP) : c.getDiscountValue();
            if (c.getMaxDiscount() != null) raw = raw.min(c.getMaxDiscount());
            couponTotal = money(raw.min(eligibleSum));
            BigDecimal left = couponTotal;
            for (int k = 0; k < eligible.size(); k++) { // proportional split; the last eligible line takes the rounding remainder so shares add up exactly
                int i = eligible.get(k); PricedLine pl = priced.get(i);
                BigDecimal share = k == eligible.size() - 1 ? left : money(couponTotal.multiply(pl.lineAfterPromotion()).divide(eligibleSum, 6, RoundingMode.HALF_UP));
                share = share.min(left).min(pl.lineAfterPromotion()); left = left.subtract(share);
                priced.set(i, new PricedLine(pl.sku(), pl.unitPrice(), pl.promoDiscountPerUnit(), pl.promotionId(), pl.promotionName(), pl.quantity(), pl.lineAfterPromotion(), share, money(pl.lineAfterPromotion().subtract(share))));
            }
            couponTotal = couponTotal.subtract(left);
        }
        BigDecimal total = money(afterPromo.subtract(couponTotal));
        return new Quote(priced, money(subtotal), money(promoTotal), money(couponTotal), total, code);
    }

    boolean eligible(Coupon c, QuoteLine l) {
        if (c.getCategoryId() != null && !c.getCategoryId().equals(l.categoryId())) return false;
        return c.getSellerId() == null || c.getSellerId().toString().equals(l.sellerId());
    }

    /** Throws a specific, user-presentable error for every way a coupon can be unusable. */
    Coupon validate(String code, UUID userId, BigDecimal afterPromo, List<QuoteLine> lines, List<PricedLine> priced) {
        Coupon c = coupons.findByCodeIgnoreCase(code).orElseThrow(() -> ApiException.notFound("COUPON_NOT_FOUND", "This coupon code does not exist"));
        Instant now = Instant.now();
        if (!"ACTIVE".equals(c.getStatus())) throw ApiException.badRequest("COUPON_INACTIVE", "This coupon is not active");
        if (now.isBefore(c.getValidFrom())) throw ApiException.badRequest("COUPON_NOT_STARTED", "This coupon is not valid yet");
        if (now.isAfter(c.getValidTo())) throw ApiException.badRequest("COUPON_EXPIRED", "This coupon has expired");
        if (c.getRestrictedUserId() != null && !c.getRestrictedUserId().equals(userId)) throw ApiException.forbidden("COUPON_USER_RESTRICTED", "This coupon is not available for your account");
        if (c.getUsageLimit() != null && c.getUsedCount() >= c.getUsageLimit()) throw ApiException.badRequest("COUPON_USAGE_EXCEEDED", "This coupon has been fully redeemed");
        if (userId != null && redemptions.countByCouponIdAndUserIdAndStatus(c.getId(), userId, "APPLIED") >= c.getPerUserLimit()) throw ApiException.badRequest("COUPON_ALREADY_USED", "You have already used this coupon");
        if (afterPromo.compareTo(c.getMinOrderAmount()) < 0) throw ApiException.badRequest("COUPON_MIN_ORDER", "Spend at least " + c.getMinOrderAmount().toPlainString() + " to use this coupon");
        if (lines.stream().noneMatch(l -> eligible(c, l))) throw ApiException.badRequest("COUPON_NOT_ELIGIBLE", "This coupon does not apply to the items in your cart");
        return c;
    }

    // ---- redemption (atomic) ---------------------------------------------------------------------------------------------------------------
    /** Idempotent per (coupon, order). The conditional UPDATE is the concurrency guard: the usage limit can never be exceeded. */
    @Transactional
    public Redemption redeem(String code, UUID userId, String orderRef, BigDecimal amount) {
        Coupon c = coupons.findByCodeIgnoreCase(code).orElseThrow(() -> ApiException.notFound("COUPON_NOT_FOUND", "This coupon code does not exist"));
        Optional<Redemption> existing = redemptions.findByCouponIdAndOrderRef(c.getId(), orderRef);
        if (existing.isPresent()) return existing.get();
        Instant now = Instant.now();
        if (now.isBefore(c.getValidFrom()) || now.isAfter(c.getValidTo())) throw ApiException.badRequest("COUPON_EXPIRED", "This coupon is not valid right now");
        if (c.getRestrictedUserId() != null && !c.getRestrictedUserId().equals(userId)) throw ApiException.forbidden("COUPON_USER_RESTRICTED", "This coupon is not available for your account");
        if (coupons.claim(c.getId()) != 1) throw ApiException.badRequest("COUPON_USAGE_EXCEEDED", "This coupon has been fully redeemed or is inactive");
        if (redemptions.countByCouponIdAndUserIdAndStatus(c.getId(), userId, "APPLIED") >= c.getPerUserLimit()) throw ApiException.badRequest("COUPON_ALREADY_USED", "You have already used this coupon"); // rolls the claim back
        Redemption r = new Redemption(); r.setId(UUID.randomUUID()); r.setCouponId(c.getId()); r.setUserId(userId); r.setOrderRef(orderRef); r.setDiscountAmount(money(amount));
        return redemptions.save(r);
    }

    /** Order cancelled / payment failed: give the use back. Idempotent. */
    @Transactional
    public int reverse(String orderRef) {
        int n = 0;
        for (Redemption r : redemptions.findByOrderRef(orderRef)) if ("APPLIED".equals(r.getStatus())) { r.setStatus("REVERSED"); redemptions.save(r); coupons.unclaim(r.getCouponId()); n++; }
        return n;
    }

    // ---- price history ---------------------------------------------------------------------------------------------------------------------
    @Transactional
    public void recordPriceChange(String sku, UUID sellerId, BigDecimal oldPrice, BigDecimal newPrice, UUID by) {
        PriceHistory h = new PriceHistory(); h.setId(UUID.randomUUID()); h.setSku(sku.toUpperCase()); h.setSellerId(sellerId); h.setOldPrice(oldPrice == null ? null : money(oldPrice)); h.setNewPrice(money(newPrice)); h.setChangedBy(by); history.save(h);
    }

    public Page<PriceHistory> priceHistory(UUID seller, String sku, int page, int size) { return history.search(seller, sku == null ? "" : sku.trim().toUpperCase(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100))); }

    // ---- admin management ------------------------------------------------------------------------------------------------------------------
    public Page<Coupon> couponList(AuthUser u, int page, int size) { require(u, "MANAGE_COUPONS"); return coupons.findAllByOrderByCreatedAtDesc(PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100))); }

    public Coupon createCoupon(AuthUser u, Coupon c) {
        require(u, "MANAGE_COUPONS");
        c.setCode(c.getCode().trim().toUpperCase());
        if (coupons.existsByCodeIgnoreCase(c.getCode())) throw ApiException.conflict("COUPON_EXISTS", "A coupon with this code already exists");
        c.setId(UUID.randomUUID()); c.setCreatedBy(u.userId()); c.setUsedCount(0); c.setDiscountValue(money(c.getDiscountValue())); c.setMinOrderAmount(money(c.getMinOrderAmount()));
        if (c.getMaxDiscount() != null) c.setMaxDiscount(money(c.getMaxDiscount()));
        return coupons.save(c);
    }

    /** Single-use fixed-amount coupon issued by the loyalty programme when points are redeemed. The code is random, valid once, for a limited time. */
    public Coupon issueRewardCoupon(String code, BigDecimal amount, int validDays, String description) {
        Coupon c = new Coupon(); c.setId(UUID.randomUUID()); c.setCode(code.trim().toUpperCase()); c.setDescription(description); c.setDiscountType("FIXED"); c.setDiscountValue(money(amount)); c.setMinOrderAmount(money(amount.multiply(BigDecimal.valueOf(4))));
        c.setUsageLimit(1); c.setPerUserLimit(1); c.setUsedCount(0); c.setValidFrom(Instant.now().minusSeconds(60)); c.setValidTo(Instant.now().plus(java.time.Duration.ofDays(validDays))); c.setStatus("ACTIVE"); c.setCreatedBy(new UUID(0L, 0L));
        return coupons.save(c);
    }

    public Coupon updateCoupon(AuthUser u, UUID id, String status, Instant validTo, Integer usageLimit) {
        require(u, "MANAGE_COUPONS");
        Coupon c = coupons.findById(id).orElseThrow(() -> ApiException.notFound("COUPON_NOT_FOUND", "Coupon not found"));
        if (validTo != null) { if (!validTo.isAfter(c.getValidFrom())) throw ApiException.badRequest("INVALID_DATES", "The end date must be after the start date"); c.setValidTo(validTo); }
        if (usageLimit != null) { if (usageLimit < c.getUsedCount()) throw ApiException.badRequest("LIMIT_BELOW_USAGE", "The limit cannot be below the " + c.getUsedCount() + " redemptions already made"); c.setUsageLimit(usageLimit); }
        if (status != null) c.setStatus(status);
        return coupons.save(c);
    }

    public Page<Promotion> promotionList(AuthUser u, int page, int size) { require(u, "MANAGE_COUPONS"); return promotions.findAllByOrderByCreatedAtDesc(PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100))); }

    public Promotion createPromotion(AuthUser u, Promotion p) {
        require(u, "MANAGE_COUPONS");
        p.setId(UUID.randomUUID()); p.setCreatedBy(u.userId()); p.setDiscountValue(money(p.getDiscountValue()));
        return promotions.save(p);
    }

    public Promotion setPromotionStatus(AuthUser u, UUID id, String status) {
        require(u, "MANAGE_COUPONS");
        Promotion p = promotions.findById(id).orElseThrow(() -> ApiException.notFound("PROMOTION_NOT_FOUND", "Promotion not found")); p.setStatus(status); return promotions.save(p);
    }

    public List<Promotion> livePromotions() { Instant n = Instant.now(); return promotions.findByStatusAndStartsAtLessThanEqualAndEndsAtGreaterThan("ACTIVE", n, n); }

    public Map<String, Object> report(AuthUser u) {
        require(u, "MANAGE_COUPONS");
        Map<String, Object> m = new LinkedHashMap<>(); List<Map<String, Object>> rows = new ArrayList<>(); BigDecimal total = BigDecimal.ZERO; long uses = 0;
        for (Coupon c : coupons.findAll()) {
            BigDecimal given = redemptions.findAll().stream().filter(r -> r.getCouponId().equals(c.getId()) && "APPLIED".equals(r.getStatus())).map(Redemption::getDiscountAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            long n = redemptions.countByCouponIdAndStatus(c.getId(), "APPLIED"); total = total.add(given); uses += n;
            Map<String, Object> r = new LinkedHashMap<>(); r.put("code", c.getCode()); r.put("status", c.getStatus()); r.put("redemptions", n); r.put("usageLimit", c.getUsageLimit()); r.put("discountGiven", given); rows.add(r);
        }
        m.put("coupons", rows); m.put("totalRedemptions", uses); m.put("totalDiscountGiven", money(total)); m.put("livePromotions", livePromotions().size());
        return m;
    }
}
