package com.shop.pricing.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "PriceHistory") @Table(name = "price_history") @Getter @Setter @NoArgsConstructor
    public static class PriceHistory {
        @Id private UUID id; private String sku;
        @Column(name = "seller_id") private UUID sellerId;
        @Column(name = "old_price") private BigDecimal oldPrice;
        @Column(name = "new_price") private BigDecimal newPrice;
        @Column(name = "changed_by") private UUID changedBy;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "Promotion") @Table(name = "promotions") @Getter @Setter @NoArgsConstructor
    public static class Promotion {
        @Id private UUID id; private String name; private String kind;
        @Column(name = "discount_type") private String discountType;
        @Column(name = "discount_value") private BigDecimal discountValue;
        @Column(name = "scope_type") private String scopeType = "ALL";
        @Column(name = "scope_value") private String scopeValue;
        @Column(name = "starts_at") private Instant startsAt;
        @Column(name = "ends_at") private Instant endsAt;
        private String status = "ACTIVE";
        @Column(name = "created_by") private UUID createdBy;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "Coupon") @Table(name = "coupons") @Getter @Setter @NoArgsConstructor
    public static class Coupon {
        @Id private UUID id; private String code; private String description;
        @Column(name = "discount_type") private String discountType;
        @Column(name = "discount_value") private BigDecimal discountValue;
        @Column(name = "min_order_amount") private BigDecimal minOrderAmount = BigDecimal.ZERO;
        @Column(name = "max_discount") private BigDecimal maxDiscount;
        @Column(name = "usage_limit") private Integer usageLimit;
        @Column(name = "used_count") private int usedCount;
        @Column(name = "per_user_limit") private int perUserLimit = 1;
        @Column(name = "valid_from") private Instant validFrom;
        @Column(name = "valid_to") private Instant validTo;
        @Column(name = "category_id") private String categoryId;
        @Column(name = "seller_id") private UUID sellerId;
        @Column(name = "restricted_user_id") private UUID restrictedUserId;
        private String status = "ACTIVE";
        @Column(name = "created_by") private UUID createdBy;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "CouponRedemption") @Table(name = "coupon_redemptions") @Getter @Setter @NoArgsConstructor
    public static class Redemption {
        @Id private UUID id;
        @Column(name = "coupon_id") private UUID couponId;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "order_ref") private String orderRef;
        @Column(name = "discount_amount") private BigDecimal discountAmount;
        private String status = "APPLIED";
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}
