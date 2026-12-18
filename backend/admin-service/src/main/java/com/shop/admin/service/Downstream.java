package com.shop.admin.service;

import com.shop.common.client.InternalClient;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/** Typed wrapper over the Identity and Authorization internal APIs. All calls fail closed. */
@Component
public class Downstream {
    private final InternalClient identity;
    private final InternalClient authz;

    public Downstream(@Qualifier("identityClient") InternalClient identity, @Qualifier("authzClient") InternalClient authz) {
        this.identity = identity; this.authz = authz;
    }

    public record UserRef(UUID userId, boolean created) {}
    public record UserInfo(UUID userId, String email, String username, String userType, String status) {}
    public record MfaSetup(String secret, String otpauthUri) {}
    record Decision(boolean allowed, String reason, String policy) {}

    public void requirePermission(UUID userId, String userType, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", userId, "userType", userType, "permission", permission, "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }

    public void assignRole(UUID userId, String roleCode, UUID by) {
        authz.post("/api/internal/authz/assign", Map.of("userId", userId, "roleCode", roleCode, "assignedBy", by), Map.class);
    }

    public UserRef createAdminUser(String username, String email, String phone) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("username", username); body.put("email", email); if (phone != null && !phone.isBlank()) body.put("phone", phone);
        return identity.post("/api/internal/identity/admins", body, UserRef.class);
    }

    public UserInfo user(UUID id) { return identity.get("/api/internal/identity/users/" + id, UserInfo.class); }
    public void setPassword(UUID id, String password) { identity.post("/api/internal/identity/users/" + id + "/password", Map.of("password", password), Void.class); }
    public MfaSetup mfaSetup(UUID id) { return identity.post("/api/internal/identity/users/" + id + "/mfa/setup", null, MfaSetup.class); }
    public void mfaConfirm(UUID id, String code) { identity.post("/api/internal/identity/users/" + id + "/mfa/confirm", Map.of("code", code), Void.class); }
    public void setStatus(UUID id, String status) { identity.post("/api/internal/identity/users/" + id + "/status", Map.of("status", status), Void.class); }
}