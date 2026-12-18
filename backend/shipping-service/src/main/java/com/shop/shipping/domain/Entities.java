package com.shop.shipping.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "Carrier") @Table(name = "carriers") @Getter @Setter @NoArgsConstructor
    public static class Carrier {
        @Id private UUID id; private String code; private String name;
        @Column(name = "tracking_prefix") private String trackingPrefix; @Column(name = "est_days") private int estDays = 4; private boolean active = true;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "Shipment") @Table(name = "shipments") @Getter @Setter @NoArgsConstructor
    public static class Shipment {
        @Id private UUID id;
        @Column(name = "fulfilment_id") private UUID fulfilmentId; @Column(name = "order_id") private UUID orderId; @Column(name = "seller_id") private String sellerId;
        private String carrier; @Column(name = "tracking_number") private String trackingNumber; private String status = "CREATED";
        @Column(name = "created_at") private Instant createdAt; @Column(name = "updated_at") private Instant updatedAt;
        @Column(name = "shipping_cost") private BigDecimal shippingCost; @Column(name = "estimated_delivery") private LocalDate estimatedDelivery; @Column(name = "delivered_at") private Instant deliveredAt;
        @Column(name = "order_number") private String orderNumber; @Version private int version;
        @Column(name = "delivery_estimate_id") private UUID deliveryEstimateId; @Column(name = "estimated_delivery_start") private LocalDate estimatedDeliveryStart;   // snapshot promised at checkout (V3)
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "ShipmentItem") @Table(name = "shipment_items") @Getter @Setter @NoArgsConstructor
    public static class Item {
        @Id private UUID id; @Column(name = "shipment_id") private UUID shipmentId; @Column(name = "order_item_id") private UUID orderItemId; private String sku; private String title; private int quantity;
    }

    @Entity(name = "TrackingEvent") @Table(name = "shipment_tracking_events") @Getter @Setter @NoArgsConstructor
    public static class Event {
        @Id private UUID id; @Column(name = "shipment_id") private UUID shipmentId; private String status; private String note; private String location;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "DeliveryAttempt") @Table(name = "delivery_attempts") @Getter @Setter @NoArgsConstructor
    public static class Attempt {
        @Id private UUID id; @Column(name = "shipment_id") private UUID shipmentId; @Column(name = "attempt_no") private int attemptNo; private String outcome; private String note;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}