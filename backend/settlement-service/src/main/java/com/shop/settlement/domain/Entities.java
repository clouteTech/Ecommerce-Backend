package com.shop.settlement.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "CommissionRule") @Table(name = "commission_rules") @Getter @Setter @NoArgsConstructor
    public static class Rule {
        @Id private UUID id; @Column(name = "scope_type") private String scopeType; @Column(name = "scope_value") private String scopeValue;
        @Column(name = "rate_percent") private BigDecimal ratePercent; private String status = "ACTIVE";
        @Column(name = "created_at") private Instant createdAt; @Column(name = "created_by") private UUID createdBy;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "SellerCommission") @Table(name = "seller_commissions") @Getter @Setter @NoArgsConstructor
    public static class Commission {
        @Id private UUID id; @Column(name = "seller_id") private String sellerId; @Column(name = "order_id") private UUID orderId; @Column(name = "order_item_id") private UUID orderItemId;
        @Column(name = "gross_amount") private BigDecimal grossAmount; @Column(name = "commission_rate") private BigDecimal commissionRate; @Column(name = "commission_amount") private BigDecimal commissionAmount;
        @Column(name = "net_amount") private BigDecimal netAmount; private String status = "EARNED"; @Column(name = "created_at") private Instant createdAt;
        @Column(name = "settlement_id") private UUID settlementId; @Column(name = "order_number") private String orderNumber; private String sku;
        @Column(name = "refunded_amount") private BigDecimal refundedAmount = BigDecimal.ZERO; @Column(name = "commission_reversed") private BigDecimal commissionReversed = BigDecimal.ZERO;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "SellerSettlement") @Table(name = "seller_settlements") @Getter @Setter @NoArgsConstructor
    public static class Settlement {
        @Id private UUID id; @Column(name = "seller_id") private String sellerId; @Column(name = "period_start") private Instant periodStart; @Column(name = "period_end") private Instant periodEnd;
        @Column(name = "gross_total") private BigDecimal grossTotal; @Column(name = "commission_total") private BigDecimal commissionTotal; @Column(name = "refund_total") private BigDecimal refundTotal; @Column(name = "net_payable") private BigDecimal netPayable;
        private String status = "DRAFT"; @Column(name = "created_at") private Instant createdAt; @Column(name = "approved_by") private UUID approvedBy; @Column(name = "approved_at") private Instant approvedAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "SellerPayout") @Table(name = "seller_payouts") @Getter @Setter @NoArgsConstructor
    public static class Payout {
        @Id private UUID id; @Column(name = "settlement_id") private UUID settlementId; @Column(name = "seller_id") private String sellerId; private BigDecimal amount; @Column(name = "bank_ref") private String bankRef;
        private String status = "PENDING"; @Column(name = "created_at") private Instant createdAt; @Column(name = "paid_at") private Instant paidAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Embeddable @Getter @Setter @NoArgsConstructor
    public static class AppliedKey implements Serializable {
        @Column(name = "refund_id") private UUID refundId; @Column(name = "order_item_id") private UUID orderItemId;
        public AppliedKey(UUID r, UUID o) { refundId = r; orderItemId = o; }
        @Override public boolean equals(Object x) { return x instanceof AppliedKey k && Objects.equals(refundId, k.refundId) && Objects.equals(orderItemId, k.orderItemId); }
        @Override public int hashCode() { return Objects.hash(refundId, orderItemId); }
    }

    @Entity(name = "RefundApplied") @Table(name = "settlement_refund_applied") @Getter @Setter @NoArgsConstructor
    public static class Applied {
        @EmbeddedId private AppliedKey key; private BigDecimal amount; @Column(name = "settlement_id") private UUID settlementId; @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}