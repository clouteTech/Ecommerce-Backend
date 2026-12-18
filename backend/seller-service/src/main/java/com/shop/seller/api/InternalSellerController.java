package com.shop.seller.api;

import com.shop.common.web.ApiException;
import com.shop.seller.domain.Entities.SellerProfile;
import com.shop.seller.domain.repo.SellerProfileRepository;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** Service-to-service lookups used by catalogue/inventory/orders (internal key required; not routed by the Gateway). */
@RestController
@RequestMapping("/api/internal/seller")
public class InternalSellerController {
    public record SellerInfo(UUID sellerId, String sellerCode, String businessName, String status, UUID userId) {}
    private final SellerProfileRepository sellers;
    public InternalSellerController(SellerProfileRepository sellers) { this.sellers = sellers; }

    static SellerInfo info(SellerProfile p) { return new SellerInfo(p.getId(), p.getSellerCode(), p.getBusinessName(), p.getStatus(), p.getUserId()); }

    @GetMapping("/by-user/{userId}")
    public SellerInfo byUser(@PathVariable UUID userId) { return sellers.findByUserId(userId).map(InternalSellerController::info).orElseThrow(() -> ApiException.notFound("NO_SELLER_PROFILE", "Create your seller profile first")); }

    @GetMapping("/approved")
    public java.util.List<SellerInfo> approved() {
        return sellers.findTop500ByStatusOrderByBusinessNameAsc("APPROVED").stream().map(InternalSellerController::info).toList();
    }

    @GetMapping("/{sellerId}")
    public SellerInfo byId(@PathVariable UUID sellerId) { return sellers.findById(sellerId).map(InternalSellerController::info).orElseThrow(() -> ApiException.notFound("SELLER_NOT_FOUND", "Seller not found")); }
}
