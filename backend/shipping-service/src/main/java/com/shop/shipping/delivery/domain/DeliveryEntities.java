package com.shop.shipping.delivery.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Delivery-estimation tables of shipping_db (migration V3). */
public final class DeliveryEntities {
    private DeliveryEntities() {}

    @Entity(name = "PincodeDirectoryEntry") @Table(name = "pincode_directory") @Getter @Setter @NoArgsConstructor
    public static class PincodeDirectoryEntry {
        public static final String FOUND = "FOUND", NOT_FOUND = "NOT_FOUND";
        @Id private UUID id;
        @Column(nullable = false, updatable = false) private String pincode;
        @Column(name = "lookup_status") private String lookupStatus;
        @Column(name = "place_name") private String placeName;
        private String district; private String state;
        private BigDecimal latitude; private BigDecimal longitude;
        private String source;
        @Column(name = "fetched_at") private Instant fetchedAt;
        @Column(name = "created_at", updatable = false) private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); if (id == null) id = UUID.randomUUID(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
        public boolean found() { return FOUND.equals(lookupStatus); }
    }

    @Entity(name = "PincodeServiceability") @Table(name = "pincode_serviceability") @Getter @Setter @NoArgsConstructor
    public static class PincodeServiceability {
        @Id private UUID id;
        @Column(name = "pincode_prefix", nullable = false, updatable = false) private String pincodePrefix;
        private boolean serviceable = true;
        @Column(name = "cod_available") private boolean codAvailable = true;
        @Column(name = "express_available") private boolean expressAvailable;
        @Column(name = "carrier_codes") private String carrierCodes;
        @Column(name = "additional_transit_days") private int additionalTransitDays;
        private String notes;
        @Column(name = "updated_by") private String updatedBy = "system";
        @Column(name = "created_at", updatable = false) private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); if (id == null) id = UUID.randomUUID(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "DeliveryEstimationRule") @Table(name = "delivery_estimation_rules") @Getter @Setter @NoArgsConstructor
    public static class DeliveryEstimationRule {
        @Id private UUID id;
        @Column(name = "shipping_method") private String shippingMethod;
        @Column(name = "min_km") private BigDecimal minKm;
        @Column(name = "max_km") private BigDecimal maxKm;
        @Column(name = "min_days") private int minDays;
        @Column(name = "max_days") private int maxDays;
        private boolean active = true;
        @Column(name = "updated_by") private String updatedBy = "system";
        @Column(name = "created_at", updatable = false) private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); if (id == null) id = UUID.randomUUID(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity(name = "DeliveryHoliday") @Table(name = "delivery_holiday_calendar") @Getter @Setter @NoArgsConstructor
    public static class DeliveryHoliday {
        @Id private UUID id;
        @Column(name = "holiday_date") private LocalDate holidayDate;
        private String name;
        private String state;
        private boolean active = true;
        @Column(name = "created_by") private String createdBy = "system";
        @Column(name = "created_at", updatable = false) private Instant createdAt;
        @PrePersist void onCreate() { createdAt = Instant.now(); if (id == null) id = UUID.randomUUID(); }
    }

    @Entity(name = "DeliveryEstimate") @Table(name = "delivery_estimates") @Getter @Setter @NoArgsConstructor
    public static class DeliveryEstimate {
        public static final String QUOTED = "QUOTED", CONFIRMED = "CONFIRMED", CANCELLED = "CANCELLED", EXPIRED = "EXPIRED";
        @Id private UUID id;
        @Column(name = "order_ref", nullable = false, updatable = false) private String orderRef;
        @Column(name = "order_id") private UUID orderId;
        @Column(name = "user_id") private UUID userId;
        private String status = QUOTED;
        private String pincode;
        @Column(name = "destination_state") private String destinationState;
        @Column(name = "shipping_method") private String shippingMethod;
        @Column(name = "order_placed_at") private Instant orderPlacedAt;
        @Column(name = "estimated_delivery_start") private LocalDate estimatedDeliveryStart;
        @Column(name = "estimated_delivery_end") private LocalDate estimatedDeliveryEnd;
        @Column(name = "max_distance_km") private BigDecimal maxDistanceKm;
        @Column(name = "split_shipment") private boolean splitShipment;
        @Column(name = "distance_basis") private String distanceBasis;
        @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String snapshot;
        @Column(name = "confirmed_at") private Instant confirmedAt;
        @Column(name = "created_at", updatable = false) private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @Version private int version;
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); if (id == null) id = UUID.randomUUID(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }
}
