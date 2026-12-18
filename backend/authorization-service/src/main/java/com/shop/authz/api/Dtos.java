package com.shop.authz.api;

import jakarta.validation.constraints.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class Dtos {
    private Dtos() {}

    public record RoleView(UUID id, String code, String name, boolean system, String status, List<String> permissions,
                           String description, Instant createdAt, Instant updatedAt, Integer version) {}
    public record RoleRequest(@NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]{2,39}$", message = "UPPER_SNAKE_CASE, 3-40 chars") String code,
                              @NotBlank @Size(max = 80) String name, @Size(max = 200) String description) {
        public RoleRequest(String code, String name) { this(code, name, null); }
    }
    /** description null = keep; version (optional) rejects the update if the role changed since it was read. */
    public record RoleUpdate(@NotBlank @Size(max = 80) String name, @Pattern(regexp = "ACTIVE|INACTIVE") String status,
                             @Size(max = 200) String description, Integer version) {
        public RoleUpdate(String name, String status) { this(name, status, null, null); }
    }
    /** PUT: replaces the whole set. */
    public record SetPermissions(@NotNull List<@NotBlank String> permissionCodes) {}
    /** POST: adds to the set. */
    public record AddPermissions(@NotEmpty List<@NotNull UUID> permissionIds) {}

    public record PermissionView(UUID id, String code, String description, boolean superAdminOnly, String name, String resource,
                                 String action, String status, boolean system, Instant createdAt) {}
    public record PermissionRequest(@NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]{2,59}$", message = "UPPER_SNAKE_CASE, 3-60 chars") String code,
                                    @NotBlank @Size(max = 200) String description, boolean superAdminOnly,
                                    @Size(max = 80) String name, @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,39}$") String resource,
                                    @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,19}$") String action) {
        public PermissionRequest(String code, String description, boolean superAdminOnly) { this(code, description, superAdminOnly, null, null, null); }
    }
    public record PermissionUpdate(@NotBlank @Size(max = 200) String description, @Size(max = 80) String name,
                                   @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,39}$") String resource, @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,19}$") String action) {
        public PermissionUpdate(String description) { this(description, null, null, null); }
    }
    public record StatusChange(@NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    public record RoleIds(@NotNull List<@NotNull UUID> roleIds) {}
    public record UserRoleView(UUID assignmentId, UUID roleId, String code, String name, String status, UUID assignedBy, Instant assignedAt) {}
    public record EffectivePermission(String code, String name, String resource, String action, List<String> viaRoles) {}
    public record EffectiveAccess(UUID userId, List<String> roles, List<EffectivePermission> permissions) {}

    public record AssignRequest(@NotNull UUID userId, @NotNull UUID roleId) {}
    public record AssignmentView(UUID id, UUID userId, UUID roleId, String roleCode, UUID assignedBy, UUID approvedBy, Instant assignedAt, Instant revokedAt) {}

    public record PolicyView(UUID id, String code, String permissionCode, String effect, Map<String, Object> condition, int priority, String status, int version, Instant updatedAt) {}
    public record PolicyRequest(@NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]{2,59}$") String code, @NotBlank String permissionCode,
                                @NotBlank @Pattern(regexp = "ALLOW|DENY") String effect, @NotEmpty Map<String, Object> condition,
                                @Min(0) @Max(10000) int priority) {}
    public record PolicyUpdate(@NotBlank @Pattern(regexp = "ALLOW|DENY") String effect, @NotEmpty Map<String, Object> condition,
                               @Min(0) @Max(10000) int priority, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    public record AuditView(UUID id, UUID actorUserId, String changeType, UUID roleId, UUID permissionId, UUID targetUserId,
                            Map<String, Object> before, Map<String, Object> after, Instant createdAt) {}

    public record CheckRequest(@NotNull UUID userId, String userType, @NotBlank String permission, Map<String, Object> context) {}
    public record CheckResponse(boolean allowed, String reason, String policy) {}

    public record MyAccess(UUID userId, List<String> roles, List<String> permissions) {}

    public record PageView<T>(List<T> items, int page, int size, long total) {}
}