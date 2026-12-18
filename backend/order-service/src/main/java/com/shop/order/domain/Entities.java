package com.shop.order.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "CustomerOrder") @Table(name = "orders") @Getter @Setter @NoArgsConstructor
    public static class Order {
        @Id private UUID id;
        @Column(name = "order_number") private String orderNumber;
        @Column(name = "user_id") private UUID userId;
        private String status;
        private BigDecimal subtotal; @Column(name = "discount_total") private BigDecimal discountTotal; @Column(name = "shipping_total") private BigDecimal shippingTotal; private BigDecimal total;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "tax_total") private BigDecimal taxTotal; @Column(name = "coupon_code") private String couponCode; @Column(name = "checkout_id") private UUID checkoutId;
        @Column(name = "payment_method") private String paymentMethod; @Column(name = "payment_status") private String paymentStatus = "PENDING"; @Column(name = "cancel_reason") private String cancelReason;
        @Column(name = "updated_at") private Instant updatedAt; @Version private int version;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "OrderItem") @Table(name = "order_items") @Getter @Setter @NoArgsConstructor
    public static class Item {
        @Id private UUID id;
        @Column(name = "order_id") private UUID orderId;
        private String sku; @Column(name = "product_id") private String productId; @Column(name = "seller_id") private String sellerId; private String title; private int quantity;
        @Column(name = "unit_price") private BigDecimal unitPrice; @Column(name = "line_total") private BigDecimal lineTotal; @Column(name = "discount_amount") private BigDecimal discountAmount;
        @Column(name = "tax_amount") private BigDecimal taxAmount; @Column(name = "image_id") private String imageId;
        @Column(name = "tax_class") private String taxClass = "STANDARD"; @Column(name = "tax_rate") private BigDecimal taxRate = BigDecimal.ZERO;
    }

    @Entity(name = "OrderAddress") @Table(name = "order_addresses") @Getter @Setter @NoArgsConstructor
    public static class Address {
        @Id private UUID id;
        @Column(name = "order_id") private UUID orderId;
        @Column(name = "recipient_name") private String recipientName; private String phone; private String line1; private String line2; private String city; private String state;
        @Column(name = "postal_code") private String postalCode; private String country = "IN";
    }

    @Entity(name = "SellerFulfilmentOrder") @Table(name = "seller_fulfilment_orders") @Getter @Setter @NoArgsConstructor
    public static class Fulfilment {
        @Id private UUID id;
        @Column(name = "order_id") private UUID orderId; @Column(name = "seller_id") private String sellerId; private String status = "PENDING";
        @Column(name = "shipping_fee") private BigDecimal shippingFee; private BigDecimal subtotal;
        @Column(name = "created_at") private Instant createdAt; @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "SellerFulfilmentItem") @Table(name = "seller_fulfilment_items") @Getter @Setter @NoArgsConstructor
    public static class FulfilmentItem {
        @Id private UUID id;
        @Column(name = "fulfilment_id") private UUID fulfilmentId; @Column(name = "order_item_id") private UUID orderItemId; private int quantity;
    }

    @Entity(name = "OrderStatusHistory") @Table(name = "order_status_history") @Getter @Setter @NoArgsConstructor
    public static class History {
        @Id private UUID id;
        @Column(name = "order_id") private UUID orderId; @Column(name = "from_status") private String fromStatus; @Column(name = "to_status") private String toStatus; private String reason; private String actor;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}
