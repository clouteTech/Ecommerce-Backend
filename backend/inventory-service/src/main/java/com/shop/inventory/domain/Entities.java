package com.shop.inventory.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "InventoryItem") @Table(name = "inventory_items") @Getter @Setter @NoArgsConstructor
    public static class Item {
        @Id private UUID id;
        @Column(name = "seller_id") private UUID sellerId;
        @Column(name = "product_id") private String productId;
        private String sku;
        @Column(name = "warehouse_code") private String warehouseCode = "MAIN";
        @Column(name = "quantity_on_hand") private int quantityOnHand;
        @Column(name = "quantity_reserved") private int quantityReserved;
        @Column(name = "low_stock_threshold") private int lowStockThreshold = 5;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist @PreUpdate void touch() { updatedAt = Instant.now(); }
        public int available() { return quantityOnHand - quantityReserved; }
    }

    @Entity(name = "InventoryMovement") @Table(name = "inventory_movements") @Getter @Setter @NoArgsConstructor
    public static class Movement {
        @Id private UUID id;
        @Column(name = "item_id") private UUID itemId;
        @Column(name = "movement_type") private String movementType;
        private int quantity;
        private String reference;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "InventoryReservation") @Table(name = "inventory_reservations") @Getter @Setter @NoArgsConstructor
    public static class Reservation {
        @Id private UUID id;
        @Column(name = "item_id") private UUID itemId;
        @Column(name = "order_ref") private String orderRef;
        private int quantity;
        private String status = "ACTIVE";
        @Column(name = "expires_at") private Instant expiresAt;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}
