package com.shop.payment.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "Payment") @Table(name = "payments") @Getter @Setter @NoArgsConstructor
    public static class Payment {
        @Id private UUID id;
        @Column(name = "order_id") private UUID orderId; @Column(name = "user_id") private UUID userId;
        private BigDecimal amount; private String currency = "INR"; private String method = "ONLINE"; private String status = "INITIATED"; private String provider;
        @Column(name = "created_at") private Instant createdAt; @Column(name = "updated_at") private Instant updatedAt;
        @Column(name = "attempt_no") private int attemptNo = 1; @Column(name = "failure_reason") private String failureReason; @Version private int version;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "PaymentTransaction") @Table(name = "payment_transactions") @Getter @Setter @NoArgsConstructor
    public static class Txn {
        @Id private UUID id;
        @Column(name = "payment_id") private UUID paymentId; private String type; private String status;
        @Column(name = "provider_txn_id") private String providerTxnId; private BigDecimal amount; private String note;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "PaymentRefund") @Table(name = "payment_refunds") @Getter @Setter @NoArgsConstructor
    public static class Refund {
        @Id private UUID id;
        @Column(name = "payment_id") private UUID paymentId; private BigDecimal amount; private String status = "PROCESSING"; private String reason;
        @Column(name = "refund_ref") private String refundRef; @Column(name = "return_id") private UUID returnId;
        @Column(name = "created_at") private Instant createdAt; @Column(name = "processed_at") private Instant processedAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}
