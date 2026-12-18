package com.shop.admin.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** JPA mapping of the approved admin_management_db tables (outbox is written with JDBC). */
public final class Entities {
    private Entities() {}

    @Entity(name = "AdminProfile") @Table(name = "admin_profiles") @Getter @Setter @NoArgsConstructor
    public static class AdminProfile {
        @Id private UUID id;
        @Column(name = "admin_code") private String adminCode;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "full_name") private String fullName;
        private String status;
        @Column(name = "created_by_admin_id") private UUID createdByAdminId;
        @Version private int version;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @Column(name = "deleted_at") private Instant deletedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "AdminInvitation") @Table(name = "admin_invitations") @Getter @Setter @NoArgsConstructor
    public static class Invitation {
        @Id private UUID id;
        @Column(name = "admin_id") private UUID adminId;
        @Column(name = "token_hash") private String tokenHash;
        private String status = "PENDING";
        @Column(name = "expires_at") private Instant expiresAt;
        @Column(name = "accepted_at") private Instant acceptedAt;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "AdminStatusHistory") @Table(name = "admin_status_history") @Getter @Setter @NoArgsConstructor
    public static class StatusHistory {
        @Id private UUID id;
        @Column(name = "admin_id") private UUID adminId;
        @Column(name = "from_status") private String fromStatus;
        @Column(name = "to_status") private String toStatus;
        private String reason;
        @Column(name = "changed_by_admin_id") private UUID changedByAdminId;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "AdminAssignment") @Table(name = "admin_assignments") @Getter @Setter @NoArgsConstructor
    public static class Assignment {
        @Id private UUID id;
        @Column(name = "admin_id") private UUID adminId;
        @Column(name = "scope_type") private String scopeType;
        @Column(name = "scope_value") private UUID scopeValue;
        @Column(name = "assigned_by_admin_id") private UUID assignedByAdminId;
        @Column(name = "revoked_at") private Instant revokedAt;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "SellerApproval") @Table(name = "seller_approvals") @Getter @Setter @NoArgsConstructor
    public static class SellerApproval {
        @Id private UUID id;
        @Column(name = "seller_id") private UUID sellerId;
        @Column(name = "admin_id") private UUID adminId;
        private String decision;
        private String remarks;
        @Column(name = "decided_at") private Instant decidedAt;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); if (decidedAt == null) decidedAt = createdAt; }
    }

    @Entity(name = "ProductModeration") @Table(name = "product_moderation") @Getter @Setter @NoArgsConstructor
    public static class ProductModeration {
        @Id private UUID id;
        @Column(name = "product_id") private UUID productId;
        @Column(name = "seller_id") private UUID sellerId;
        @Column(name = "admin_id") private UUID adminId;
        private String status;
        private String remarks;
        @Column(name = "reviewed_at") private Instant reviewedAt;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "AdminOperation") @Table(name = "admin_operations") @Getter @Setter @NoArgsConstructor
    public static class Operation {
        @Id private UUID id;
        @Column(name = "idempotency_key") private String idempotencyKey;
        private String operation;
        @Column(name = "admin_id") private UUID adminId;
        private String step;
        private String state;
        @Column(name = "retry_count") private int retryCount;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }
}