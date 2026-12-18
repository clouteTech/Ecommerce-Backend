package com.shop.pricing.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.pricing.domain.Entities.*;
import com.shop.pricing.service.PricingService;
import com.shop.common.client.InternalClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class PricingController {
    public record CouponBody(@NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{4,30}$", message = "4-30 letters, digits, - or _") String code, @NotBlank @Size(max = 200) String description,
                             @NotBlank @Pattern(regexp = "PERCENT|FIXED") String discountType, @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal discountValue,
                             @DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal minOrderAmount, @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal maxDiscount,
                             @Min(1) Integer usageLimit, @Min(1) @Max(1000) Integer perUserLimit, @NotNull Instant validFrom, @NotNull Instant validTo,
                             @Size(max = 60) String categoryId, UUID sellerId, UUID restrictedUserId) {}
    public record CouponUpdate(@Pattern(regexp = "ACTIVE|INACTIVE") String status, Instant validTo, @Min(1) Integer usageLimit) {}
    public record PromotionBody(@NotBlank @Size(min = 3, max = 100) String name, @NotBlank @Pattern(regexp = "DISCOUNT|OFFER|CAMPAIGN") String kind, @NotBlank @Pattern(regexp = "PERCENT|FIXED") String discountType,
                                @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal discountValue, @NotBlank @Pattern(regexp = "ALL|CATEGORY|SELLER|PRODUCT") String scopeType, @Size(max = 60) String scopeValue,
                                @NotNull Instant startsAt, @NotNull Instant endsAt) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}
    public record LineBody(@NotBlank String sku, String productId, String categoryId, String sellerId, @NotNull @DecimalMin("0.01") BigDecimal unitPrice, @Min(1) @Max(1000) int quantity) {}
    public record QuoteBody(UUID userId, String couponCode, @NotEmpty @Size(max = 100) List<@Valid LineBody> lines) {}
    public record RedeemBody(@NotBlank String couponCode, @NotNull UUID userId, @NotBlank @Size(max = 60) String orderRef, @NotNull @DecimalMin("0.01") BigDecimal amount) {}
    public record ReverseBody(@NotBlank @Size(max = 60) String orderRef) {}
    public record PriceChangeBody(@NotBlank String sku, @NotNull UUID sellerId, BigDecimal oldPrice, @NotNull @DecimalMin("0.01") BigDecimal newPrice, @NotNull UUID changedBy) {}

    private final PricingService svc; private final InternalClient sellerClient;
    public PricingController(PricingService svc, @Qualifier("sellerClient") InternalClient sellerClient) { this.svc = svc; this.sellerClient = sellerClient; }

    static <T> Map<String, Object> page(Page<T> p) { return Map.of("items", p.getContent(), "page", p.getNumber(), "size", p.getSize(), "total", p.getTotalElements(), "totalPages", p.getTotalPages()); }

    // ---- public ----
    @GetMapping("/api/catalog/promotions") public List<Map<String, Object>> live() {
        return svc.livePromotions().stream().map(p -> Map.<String, Object>of("id", p.getId(), "name", p.getName(), "kind", p.getKind(), "discountType", p.getDiscountType(), "discountValue", p.getDiscountValue(), "endsAt", p.getEndsAt())).toList();
    }

    // ---- admin / super admin ----
    @GetMapping("/api/admin/pricing/coupons") public Map<String, Object> coupons(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return page(svc.couponList(u, page, size)); }
    @PostMapping("/api/admin/pricing/coupons") @ResponseStatus(HttpStatus.CREATED)
    public Coupon createCoupon(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody CouponBody b) {
        if (!b.validTo().isAfter(b.validFrom())) throw ApiException.badRequest("INVALID_DATES", "The end date must be after the start date");
        if ("PERCENT".equals(b.discountType()) && b.discountValue().compareTo(new BigDecimal("90")) > 0) throw ApiException.badRequest("INVALID_PERCENT", "A percentage discount can be at most 90");
        Coupon c = new Coupon(); c.setCode(b.code()); c.setDescription(b.description()); c.setDiscountType(b.discountType()); c.setDiscountValue(b.discountValue()); c.setMinOrderAmount(b.minOrderAmount() == null ? BigDecimal.ZERO : b.minOrderAmount());
        c.setMaxDiscount(b.maxDiscount()); c.setUsageLimit(b.usageLimit()); c.setPerUserLimit(b.perUserLimit() == null ? 1 : b.perUserLimit()); c.setValidFrom(b.validFrom()); c.setValidTo(b.validTo());
        c.setCategoryId(b.categoryId() == null || b.categoryId().isBlank() ? null : b.categoryId()); c.setSellerId(b.sellerId()); c.setRestrictedUserId(b.restrictedUserId());
        return svc.createCoupon(u, c);
    }
    @PutMapping("/api/admin/pricing/coupons/{id}") public Coupon updateCoupon(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody CouponUpdate b) { return svc.updateCoupon(u, id, b.status(), b.validTo(), b.usageLimit()); }
    @GetMapping("/api/admin/pricing/promotions") public Map<String, Object> promotions(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return page(svc.promotionList(u, page, size)); }
    @PostMapping("/api/admin/pricing/promotions") @ResponseStatus(HttpStatus.CREATED)
    public Promotion createPromotion(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody PromotionBody b) {
        if (!b.endsAt().isAfter(b.startsAt())) throw ApiException.badRequest("INVALID_DATES", "The end date must be after the start date");
        if ("PERCENT".equals(b.discountType()) && b.discountValue().compareTo(new BigDecimal("90")) > 0) throw ApiException.badRequest("INVALID_PERCENT", "A percentage discount can be at most 90");
        if (!"ALL".equals(b.scopeType()) && (b.scopeValue() == null || b.scopeValue().isBlank())) throw ApiException.badRequest("SCOPE_VALUE_REQUIRED", "Choose what the promotion applies to");
        Promotion p = new Promotion(); p.setName(b.name()); p.setKind(b.kind()); p.setDiscountType(b.discountType()); p.setDiscountValue(b.discountValue()); p.setScopeType(b.scopeType()); p.setScopeValue("ALL".equals(b.scopeType()) ? null : b.scopeValue().trim()); p.setStartsAt(b.startsAt()); p.setEndsAt(b.endsAt());
        return svc.createPromotion(u, p);
    }
    @PutMapping("/api/admin/pricing/promotions/{id}/status") public Promotion promotionStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.setPromotionStatus(u, id, b.status()); }
    @GetMapping("/api/admin/pricing/price-history") public Map<String, Object> adminHistory(@RequestParam(required = false) String sku, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) { return page(svc.priceHistory(null, sku, page, size)); }
    @GetMapping("/api/admin/pricing/report") public Map<String, Object> report(@AuthenticationPrincipal AuthUser u) { return svc.report(u); }

    // ---- seller ----
    @GetMapping("/api/seller/pricing/price-history")
    public Map<String, Object> ownHistory(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String sku, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        record S(UUID sellerId) {}
        UUID seller = sellerClient.get("/api/internal/seller/by-user/" + u.userId(), S.class).sellerId();
        return page(svc.priceHistory(seller, sku, page, size));
    }

    // ---- internal (cart / checkout / orders / catalogue) ----
    @PostMapping("/api/internal/pricing/quote")
    public PricingService.Quote quote(@Valid @RequestBody QuoteBody b) { return svc.quote(b.userId(), b.couponCode(), b.lines().stream().map(l -> new PricingService.QuoteLine(l.sku(), l.productId(), l.categoryId(), l.sellerId(), l.unitPrice(), l.quantity())).toList()); }
    public record IssueBody(@NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{8,30}$") String code, @NotNull @DecimalMin("1") BigDecimal amount, @Min(1) @Max(365) int validDays, @NotBlank @Size(max = 200) String description) {}
    @PostMapping("/api/internal/pricing/coupons/issue") @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> issue(@Valid @RequestBody IssueBody b) { Coupon c = svc.issueRewardCoupon(b.code(), b.amount(), b.validDays(), b.description()); return Map.of("code", c.getCode(), "amount", c.getDiscountValue(), "validTo", c.getValidTo()); }
    @PostMapping("/api/internal/pricing/redeem") @ResponseStatus(HttpStatus.CREATED)
    public Redemption redeem(@Valid @RequestBody RedeemBody b) { return svc.redeem(b.couponCode(), b.userId(), b.orderRef(), b.amount()); }
    @PostMapping("/api/internal/pricing/reverse") public Map<String, Integer> reverse(@Valid @RequestBody ReverseBody b) { return Map.of("reversed", svc.reverse(b.orderRef())); }
    @PostMapping("/api/internal/pricing/price-changes") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void priceChange(@Valid @RequestBody PriceChangeBody b) { svc.recordPriceChange(b.sku(), b.sellerId(), b.oldPrice(), b.newPrice(), b.changedBy()); }
}
