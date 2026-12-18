package com.shop.seller.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "SellerProfile") @Table(name = "seller_profiles") @Getter @Setter @NoArgsConstructor
    public static class SellerProfile {
        @Id private UUID id;
        @Column(name = "seller_code") private String sellerCode;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "business_name") private String businessName;
        private String status = "DRAFT";
        @Version private int version;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "KycDocument") @Table(name = "seller_kyc_documents") @Getter @Setter @NoArgsConstructor
    public static class KycDocument {
        @Id private UUID id;
        @Column(name = "seller_id") private UUID sellerId;
        @Column(name = "document_type") private String documentType;
        @Column(name = "object_key") private String objectKey;
        @Column(name = "original_name") private String originalName;
        private String status = "PENDING";
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "BankAccount") @Table(name = "seller_bank_accounts") @Getter @Setter @NoArgsConstructor
    public static class BankAccount {
        @Id private UUID id;
        @Column(name = "seller_id") private UUID sellerId;
        @Column(name = "account_holder") private String accountHolder;
        @Column(name = "bank_name") private String bankName;
        private String ifsc;
        @Column(name = "account_number_ciphertext") private String accountNumberCiphertext;
        @Column(name = "account_last4") private String accountLast4;
        private String status = "ACTIVE";
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "SellerStatusHistory") @Table(name = "seller_status_history") @Getter @Setter @NoArgsConstructor
    public static class StatusHistory {
        @Id private UUID id;
        @Column(name = "seller_id") private UUID sellerId;
        @Column(name = "from_status") private String fromStatus;
        @Column(name = "to_status") private String toStatus;
        private String reason;
        @Column(name = "changed_by") private UUID changedBy;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}