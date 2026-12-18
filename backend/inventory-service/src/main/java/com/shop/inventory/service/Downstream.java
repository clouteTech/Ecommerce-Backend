package com.shop.inventory.service;

import com.shop.common.client.InternalClient;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class Downstream {
    private final InternalClient authz, seller, catalog;

    public Downstream(@Qualifier("authzClient") InternalClient authz, @Qualifier("sellerClient") InternalClient seller, @Qualifier("catalogClient") InternalClient catalog) {
        this.authz = authz; this.seller = seller; this.catalog = catalog;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    public record SellerInfo(UUID sellerId, String sellerCode, String businessName, String status) {}
    public record SkuInfo(String sku, String variantId, String productId, String productTitle, String sellerId, String productStatus, String variantStatus) {}

    public void require(UUID userId, String userType, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", userId, "userType", userType, "permission", permission, "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }

    public SellerInfo sellerOf(UUID userId) { return seller.get("/api/internal/seller/by-user/" + userId, SellerInfo.class); }

    public SkuInfo[] skus(List<String> skus) { return catalog.get("/api/internal/catalog/skus?skus=" + String.join(",", skus), SkuInfo[].class); }
}
