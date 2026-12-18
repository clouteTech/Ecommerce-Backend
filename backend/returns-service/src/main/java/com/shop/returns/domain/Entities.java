package com.shop.returns.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "ReturnRequest") @Table(name = "returns") @Getter @Setter @NoArgsConstructor
    public static class Ret {
        @Id private UUID id;
        @Column(name = "order_id") private UUID orderId; @Column(name = "user_id") private UUID userId; @Column(name = "seller_id") private String sellerId;
        private String status = "REQUESTED"; private String reason; private String comments;
        @Column(name = "created_at") private Instant createdAt; @Column(name = "updated_at") private Instant updatedAt;
        @Column(name = "decision_note") private String decisionNote; @Column(name = "refund_amount") private BigDecimal refundAmount; @Column(name = "order_number") private String orderNumber; private boolean restock; @Version private int version;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "ReturnItem") @Table(name = "return_items") @Getter @Setter @NoArgsConstructor
    public static class Item {
        @Id private UUID id; @Column(name = "return_id") private UUID returnId; @Column(name = "order_item_id") private UUID orderItemId; private String sku; private int quantity; private String title;
        @Column(name = "refund_amount") private BigDecimal refundAmount = BigDecimal.ZERO;
    }

    @Entity(name = "RefundRecord") @Table(name = "refunds") @Getter @Setter @NoArgsConstructor
    public static class Refund {
        @Id private UUID id; @Column(name = "return_id") private UUID returnId; @Column(name = "order_id") private UUID orderId; private BigDecimal amount; private String status = "PENDING";
        @Column(name = "payment_ref") private String paymentRef; @Column(name = "created_at") private Instant createdAt; @Column(name = "failure_reason") private String failureReason; @Column(name = "processed_at") private Instant processedAt; private int attempts;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "ReturnHistory") @Table(name = "return_status_history") @Getter @Setter @NoArgsConstructor
    public static class History {
        @Id private UUID id; @Column(name = "return_id") private UUID returnId; @Column(name = "from_status") private String fromStatus; @Column(name = "to_status") private String toStatus; private String note; private String actor;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}