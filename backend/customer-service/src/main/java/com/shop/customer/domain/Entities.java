package com.shop.customer.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "CustomerProfile") @Table(name = "customer_profiles") @Getter @Setter @NoArgsConstructor
    public static class Profile {
        @Id private UUID id;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "full_name") private String fullName;
        private String phone;
        private String status = "ACTIVE";
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "CustomerAddress") @Table(name = "customer_addresses") @Getter @Setter @NoArgsConstructor
    public static class Address {
        @Id private UUID id;
        @Column(name = "customer_id") private UUID customerId;
        @Column(name = "recipient_name") private String recipientName;
        private String phone; private String line1; private String line2; private String city; private String state;
        @Column(name = "postal_code") private String postalCode;
        @Column(name = "is_default") private boolean defaultAddress;
        private String label = "Home"; private String country = "IN";
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @Column(name = "deleted_at") private Instant deletedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "CustomerPreferences") @Table(name = "customer_preferences") @Getter @Setter @NoArgsConstructor
    public static class Preferences {
        @Id @Column(name = "customer_id") private UUID customerId;
        @Column(name = "marketing_email") private boolean marketingEmail;
        @Column(name = "order_updates") private boolean orderUpdates = true;
        @Column(name = "price_alerts") private boolean priceAlerts;
        private String language = "en";
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist @PreUpdate void touch() { updatedAt = Instant.now(); }
    }

    @Entity(name = "WishlistItem") @Table(name = "wishlist_items") @Getter @Setter @NoArgsConstructor
    public static class WishlistItem {
        @Id private UUID id;
        @Column(name = "customer_id") private UUID customerId;
        @Column(name = "product_id") private String productId;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity(name = "CustomerActivity") @Table(name = "customer_activity_log") @Getter @Setter @NoArgsConstructor
    public static class Activity {
        @Id private UUID id;
        @Column(name = "customer_id") private UUID customerId;
        private String action; private String detail;
        @Column(name = "actor_user_id") private UUID actorUserId;
        @Column(name = "created_at") private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}
