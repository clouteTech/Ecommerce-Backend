package com.shop.catalog.service;

import com.shop.common.client.InternalClient;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class Downstream {
    private final InternalClient authz, seller, admin, pricing;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Downstream.class);

    public Downstream(@Qualifier("authzClient") InternalClient authz, @Qualifier("sellerClient") InternalClient seller, @Qualifier("adminClient") InternalClient admin, @Qualifier("pricingClient") InternalClient pricing) {
        this.authz = authz; this.seller = seller; this.admin = admin; this.pricing = pricing;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    public record SellerInfo(UUID sellerId, String sellerCode, String businessName, String status) {}

    public void require(UUID userId, String userType, String permission, Map<String, Object> ctx) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", userId, "userType", userType, "permission", permission, "context", ctx), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }

    /** Allowed when the user holds at least one of the permissions. */
    public void requireAny(UUID userId, String userType, String... permissions) {
        for (String permission : permissions) {
            Decision d = authz.post("/api/internal/authz/check", Map.of("userId", userId, "userType", userType, "permission", permission, "context", Map.of()), Decision.class);
            if (d != null && d.allowed()) return;
        }
        throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + String.join(" or ", permissions) + " permission");
    }

    public SellerInfo sellerOf(UUID userId) { return seller.get("/api/internal/seller/by-user/" + userId, SellerInfo.class); }
    public java.util.List<SellerInfo> approvedSellers() {
        return java.util.List.of(seller.get("/api/internal/seller/approved", SellerInfo[].class));
    }

    public SellerInfo sellerById(UUID sellerId) { return seller.get("/api/internal/seller/" + sellerId, SellerInfo.class); }

    /** Tax classes that currently have an active rate (pricing_db.tax_rates). An unreachable pricing service means the class cannot be validated, so the change is refused. */
    @SuppressWarnings("unchecked")
    public java.util.List<String> taxClasses() { return pricing.get("/api/internal/pricing/tax/classes", java.util.List.class); }

    /** Best effort: the price itself is already saved; a pricing outage only delays the history entry. */
    public void recordPriceChange(String sku, String sellerId, java.math.BigDecimal oldPrice, java.math.BigDecimal newPrice, UUID by) {
        try {
            Map<String, Object> b = new HashMap<>(); b.put("sku", sku); b.put("sellerId", sellerId); b.put("oldPrice", oldPrice); b.put("newPrice", newPrice); b.put("changedBy", by);
            pricing.post("/api/internal/pricing/price-changes", b, Void.class);
        } catch (RuntimeException e) { log.warn("Price history not recorded for {}: {}", sku, e.getMessage()); }
    }

    /** Mirrors the review into admin_management_db.product_moderation. */
    public void recordModeration(String productId, String sellerId, UUID adminUserId, String status, String remarks) {
        Map<String, Object> b = new HashMap<>();
        b.put("productId", productId); b.put("sellerId", sellerId); b.put("adminUserId", adminUserId); b.put("status", status); b.put("remarks", remarks);
        admin.post("/api/internal/admin/product-moderation", b, Void.class);
    }
}
