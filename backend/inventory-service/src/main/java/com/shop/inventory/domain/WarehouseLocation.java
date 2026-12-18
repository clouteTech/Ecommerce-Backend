package com.shop.inventory.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.UUID;

/** Physical location of a warehouse (table warehouse_locations, owned by inventory-service). */
@Entity(name = "WarehouseLocation") @Table(name = "warehouse_locations") @Getter @Setter @NoArgsConstructor
public class WarehouseLocation {
    public static final String ACTIVE = "ACTIVE", INACTIVE = "INACTIVE", PENDING_LOCATION = "PENDING_LOCATION";
    public static final String PINCODE_CENTROID = "PINCODE_CENTROID", ADMIN_SUPPLIED = "ADMIN_SUPPLIED";
    /** How precise a verified location is (column location_precision). */
    public static final String PRECISION_PINCODE = "PINCODE", PRECISION_ADDRESS = "ADDRESS", PRECISION_COORDINATES = "COORDINATES";

    @Id @Column(name = "warehouse_id") private UUID warehouseId;
    @Column(name = "warehouse_code", nullable = false, updatable = false) private String warehouseCode;
    @Column(name = "warehouse_name") private String warehouseName;
    private String address;
    private String city;
    private String state;
    private String country = "IN";
    private String pincode;
    private BigDecimal latitude;
    private BigDecimal longitude;
    @Column(name = "processing_days") private int processingDays = 1;
    @Column(name = "cutoff_time") private LocalTime cutoffTime = LocalTime.of(14, 0);
    @Column(name = "active_status") private String activeStatus = PENDING_LOCATION;
    @Column(name = "coordinate_source") private String coordinateSource;
    @Column(name = "location_precision") private String locationPrecision;
    @Column(name = "location_verified_at") private Instant locationVerifiedAt;
    @Column(name = "location_verified_by") private UUID locationVerifiedBy;
    @Column(name = "created_at", updatable = false) private Instant createdAt;
    @Column(name = "updated_at") private Instant updatedAt;
    @Version private int version;

    @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
    @PreUpdate void onUpdate() { updatedAt = Instant.now(); }

    /** City, state, pincode and coordinates are present and verified, with their precision recorded (required for ACTIVE and INACTIVE). Name and street address are optional. */
    public boolean hasLocation() {
        return pincode != null && city != null && state != null
                && latitude != null && longitude != null && coordinateSource != null && locationPrecision != null && locationVerifiedAt != null;
    }
}
