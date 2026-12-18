package com.shop.cart.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "Cart") @Table(name = "carts") @Getter @Setter @NoArgsConstructor
    public static class Cart {
        @Id private UUID id;
        @Column(name = "user_id") private UUID userId;
        private String status = "ACTIVE";
        @Column(name = "coupon_code") private String couponCode;
        @Column(name = "expires_at") private Instant expiresAt;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @Version private int version;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "CartItem") @Table(name = "cart_items") @Getter @Setter @NoArgsConstructor
    public static class Item {
        @Id private UUID id;
        @Column(name = "cart_id") private UUID cartId;
        private String sku;
        @Column(name = "product_id") private String productId;
        @Column(name = "seller_id") private String sellerId;
        private int quantity;
        @Column(name = "price_at_add") private BigDecimal priceAtAdd;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist @PreUpdate void touch() { updatedAt = Instant.now(); }
    }

    @Entity(name = "CheckoutSession") @Table(name = "checkout_sessions") @Getter @Setter @NoArgsConstructor
    public static class Checkout {
        @Id private UUID id;
        @Column(name = "cart_id") private UUID cartId;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "order_ref") private String orderRef;
        @Column(name = "idempotency_key") private String idempotencyKey;
        private String status = "OPEN";
        private BigDecimal total;
        @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String snapshot;
        @Column(name = "expires_at") private Instant expiresAt;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}
