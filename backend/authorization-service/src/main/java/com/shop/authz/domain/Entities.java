package com.shop.authz.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** JPA mapping of the approved authorization_db tables (field sets unchanged). */
public final class Entities {
    private Entities() {}

    @Entity @Table(name = "roles") @Getter @Setter @NoArgsConstructor
    public static class Role {
        @Id private UUID id;
        private String code;
        private String name;
        private String description;
        @Version private Integer version;
        @Column(name = "is_system") private boolean system;
        private String status = "ACTIVE";
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        public Role(String code, String name) { this.id = UUID.randomUUID(); this.code = code; this.name = name; }
        @PrePersist void c() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void u() { updatedAt = Instant.now(); }
    }

    @Entity @Table(name = "permissions") @Getter @Setter @NoArgsConstructor
    public static class Permission {
        @Id private UUID id;
        private String code;
        private String description;
        private String name;
        private String resource;
        private String action;
        private String status = "ACTIVE";
        @Column(name = "is_system") private boolean system;
        @Version private Integer version;
        @Column(name = "super_admin_only") private boolean superAdminOnly;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        public Permission(String code, String description, boolean superAdminOnly) {
            this.id = UUID.randomUUID(); this.code = code; this.description = description; this.superAdminOnly = superAdminOnly;
            int cut = code.indexOf('_');
            this.action = limit(cut < 0 ? code : code.substring(0, cut), 20);
            this.resource = limit(cut < 0 ? code : code.substring(cut + 1), 40);
            this.name = limit(code.replace('_', ' '), 80);
        }
        private static String limit(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }
        @PrePersist void c() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void u() { updatedAt = Instant.now(); }
    }

    public static class RolePermissionId implements Serializable {
        private UUID roleId;
        private UUID permissionId;
        public RolePermissionId() {}
        public RolePermissionId(UUID roleId, UUID permissionId) { this.roleId = roleId; this.permissionId = permissionId; }
        @Override public boolean equals(Object o) { return o instanceof RolePermissionId x && Objects.equals(roleId, x.roleId) && Objects.equals(permissionId, x.permissionId); }
        @Override public int hashCode() { return Objects.hash(roleId, permissionId); }
    }

    @Entity @Table(name = "role_permissions") @IdClass(RolePermissionId.class) @Getter @Setter @NoArgsConstructor
    public static class RolePermission {
        @Id @Column(name = "role_id") private UUID roleId;
        @Id @Column(name = "permission_id") private UUID permissionId;
        @Column(name = "created_at") private Instant createdAt;
        public RolePermission(UUID roleId, UUID permissionId) { this.roleId = roleId; this.permissionId = permissionId; }
        @PrePersist void c() { createdAt = Instant.now(); }
    }

    @Entity @Table(name = "user_roles") @Getter @Setter @NoArgsConstructor
    public static class UserRole {
        @Id private UUID id;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "role_id") private UUID roleId;
        @Column(name = "assigned_by") private UUID assignedBy;
        @Column(name = "approved_by") private UUID approvedBy;
        @Column(name = "assigned_at") private Instant assignedAt;
        @Column(name = "revoked_at") private Instant revokedAt;
        public UserRole(UUID userId, UUID roleId, UUID assignedBy) { this.id = UUID.randomUUID(); this.userId = userId; this.roleId = roleId; this.assignedBy = assignedBy; }
        @PrePersist void c() { assignedAt = Instant.now(); }
    }

    @Entity @Table(name = "access_policies") @Getter @Setter @NoArgsConstructor
    public static class AccessPolicy {
        @Id private UUID id;
        private String code;
        @Column(name = "permission_id") private UUID permissionId;
        private String effect;
        @JdbcTypeCode(SqlTypes.JSON) @Column(name = "condition", columnDefinition = "jsonb") private Map<String, Object> condition;
        private int priority = 100;
        private String status = "ACTIVE";
        private int version = 1;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        public AccessPolicy(String code, UUID permissionId, String effect, Map<String, Object> condition, int priority) {
            this.id = UUID.randomUUID(); this.code = code; this.permissionId = permissionId; this.effect = effect; this.condition = condition; this.priority = priority;
        }
        @PrePersist void c() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void u() { updatedAt = Instant.now(); }
    }

    @Entity @Table(name = "permission_audit_logs") @Getter @Setter @NoArgsConstructor
    public static class AuditLog {
        @Id private UUID id;
        @Column(name = "actor_user_id") private UUID actorUserId;
        @Column(name = "change_type") private String changeType;
        @Column(name = "role_id") private UUID roleId;
        @Column(name = "permission_id") private UUID permissionId;
        @Column(name = "target_user_id") private UUID targetUserId;
        @JdbcTypeCode(SqlTypes.JSON) @Column(name = "before_value", columnDefinition = "jsonb") private Map<String, Object> beforeValue;
        @JdbcTypeCode(SqlTypes.JSON) @Column(name = "after_value", columnDefinition = "jsonb") private Map<String, Object> afterValue;
        @Column(name = "created_at") private Instant createdAt;
        public AuditLog(UUID actor, String type) { this.id = UUID.randomUUID(); this.actorUserId = actor; this.changeType = type; }
        @PrePersist void c() { createdAt = Instant.now(); }
    }
}