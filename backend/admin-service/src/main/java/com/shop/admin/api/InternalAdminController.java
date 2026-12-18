package com.shop.admin.api;

import com.shop.admin.domain.Entities.ProductModeration;
import com.shop.admin.domain.Entities.SellerApproval;
import com.shop.admin.domain.repo.AdminProfileRepository;
import com.shop.admin.domain.repo.ProductModerationRepository;
import com.shop.admin.domain.repo.SellerApprovalRepository;
import com.shop.common.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

/** Service-to-service endpoints (internal key required; not routed by the Gateway). */
@RestController
@RequestMapping("/api/internal/admin")
public class InternalAdminController {
    public record ApprovalBody(@NotNull UUID sellerId, @NotNull UUID adminUserId, @NotBlank @Pattern(regexp = "APPROVED|REJECTED|RESUBMIT") String decision, @Size(max = 300) String remarks) {}
    public record ModerationBody(@NotNull UUID productId, @NotNull UUID sellerId, @NotNull UUID adminUserId, @NotBlank @Pattern(regexp = "PENDING|APPROVED|REJECTED") String status, @Size(max = 300) String remarks) {}

    private final AdminProfileRepository profiles;
    private final SellerApprovalRepository approvals;
    private final ProductModerationRepository moderation;

    public InternalAdminController(AdminProfileRepository profiles, SellerApprovalRepository approvals, ProductModerationRepository moderation) {
        this.profiles = profiles; this.approvals = approvals; this.moderation = moderation;
    }

    private UUID activeAdmin(UUID userId) {
        var admin = profiles.findByUserIdAndDeletedAtIsNull(userId).orElseThrow(() -> ApiException.forbidden("NO_ADMIN_PROFILE", "The deciding user has no administrator profile"));
        if (!"ACTIVE".equals(admin.getStatus())) throw ApiException.forbidden("ADMIN_NOT_ACTIVE", "Only active administrators can decide");
        return admin.getId();
    }

    @PostMapping("/seller-approvals") @ResponseStatus(HttpStatus.CREATED)
    public void recordSellerApproval(@Valid @RequestBody ApprovalBody b) {
        SellerApproval a = new SellerApproval(); a.setId(UUID.randomUUID()); a.setSellerId(b.sellerId()); a.setAdminId(activeAdmin(b.adminUserId())); a.setDecision(b.decision()); a.setRemarks(b.remarks());
        approvals.save(a);
    }

    /** Records an admin review of a product (admin_management_db.product_moderation). */
    @PostMapping("/product-moderation") @ResponseStatus(HttpStatus.CREATED)
    public void recordProductModeration(@Valid @RequestBody ModerationBody b) {
        ProductModeration m = new ProductModeration(); m.setId(UUID.randomUUID()); m.setProductId(b.productId()); m.setSellerId(b.sellerId()); m.setAdminId(activeAdmin(b.adminUserId()));
        m.setStatus(b.status()); m.setRemarks(b.remarks()); m.setReviewedAt(Instant.now());
        moderation.save(m);
    }
}
