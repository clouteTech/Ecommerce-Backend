package com.shop.seller.service;

import com.shop.common.client.InternalClient;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

@Component
public class Downstream {
    private final InternalClient authz, identity, admin;

    public Downstream(@Qualifier("authzClient") InternalClient authz, @Qualifier("identityClient") InternalClient identity, @Qualifier("adminClient") InternalClient admin) {
        this.authz = authz; this.identity = identity; this.admin = admin;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    public record UserInfo(UUID userId, String email, String username, String userType, String status) {}

    public void require(UUID userId, String userType, String permission, Map<String, Object> context) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", userId, "userType", userType, "permission", permission, "context", context), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }

    public UserInfo user(UUID id) { return identity.get("/api/internal/identity/users/" + id, UserInfo.class); }

    /** Writes the decision into admin_management_db.seller_approvals. */
    public void recordApproval(UUID sellerId, UUID adminUserId, String decision, String remarks) {
        Map<String, Object> b = new java.util.HashMap<>();
        b.put("sellerId", sellerId); b.put("adminUserId", adminUserId); b.put("decision", decision); b.put("remarks", remarks);
        admin.post("/api/internal/admin/seller-approvals", b, Void.class);
    }
}
