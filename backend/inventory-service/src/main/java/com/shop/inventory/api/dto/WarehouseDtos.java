package com.shop.inventory.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request/response contracts for warehouse locations and fulfilment options. */
public final class WarehouseDtos {
    private WarehouseDtos() {}

    public static final String PINCODE_REGEX = "^[1-9][0-9]{5}$";

    /**
     * Admin update of a warehouse's location.
     * <ul>
     *   <li>activeStatus PENDING_LOCATION saves a draft: any field may be missing, and the warehouse stays out of delivery estimates.</li>
     *   <li>activeStatus ACTIVE (or INACTIVE) is accepted only when every required field is present and the pincode, state and
     *       coordinates are verified; otherwise nothing is saved and every problem is listed in fieldErrors.</li>
     * </ul>
     * Latitude/longitude are optional: when absent the pincode's centre is used. When given they must be within the configured
     * distance of that centre.
     */
    @Schema(name = "WarehouseLocationRequest")
    public record WarehouseLocationRequest(
            @Schema(description = "Warehouse name as on your records", example = "<warehouse name>") @Size(min = 3, max = 120) String warehouseName,
            @Schema(description = "Street address of the warehouse", example = "<building, street, area>") @Size(min = 5, max = 300) String address,
            @Schema(description = "City or town", example = "<city>") @Size(min = 2, max = 80) String city,
            @Schema(description = "State or union territory; must match the pincode's state", example = "<state>") @Size(min = 2, max = 60) String state,
            @Schema(description = "6-digit Indian PIN code (first digit 1-9)", example = "<6-digit pincode>")
            @Pattern(regexp = PINCODE_REGEX, message = "must be a 6-digit Indian PIN code (first digit 1-9)") String pincode,
            @Schema(description = "Optional; WGS84 latitude of the warehouse itself") @DecimalMin("6.0") @DecimalMax("37.5") BigDecimal latitude,
            @Schema(description = "Optional; WGS84 longitude of the warehouse itself") @DecimalMin("68.0") @DecimalMax("97.5") BigDecimal longitude,
            @Schema(description = "Business days to pack an order before dispatch (default 1)", example = "1") @Min(0) @Max(10) Integer processingDays,
            @Schema(description = "Orders after this time (IST) start processing the next business day (default 14:00)", type = "string", example = "14:00") LocalTime cutoffTime,
            @Schema(description = "PENDING_LOCATION saves a draft; ACTIVE / INACTIVE require a complete, verified location", example = "PENDING_LOCATION")
            @NotBlank @Pattern(regexp = "ACTIVE|INACTIVE|PENDING_LOCATION", message = "must be ACTIVE, INACTIVE or PENDING_LOCATION") String activeStatus) {
        @AssertTrue(message = "latitude and longitude must be given together")
        @Schema(hidden = true)
        public boolean isCoordinatePair() { return (latitude == null) == (longitude == null); }
    }

    public record WarehouseLocationView(UUID warehouseId, String warehouseCode, String warehouseName, String address, String city, String state, String country, String pincode,
                                        BigDecimal latitude, BigDecimal longitude, int processingDays, LocalTime cutoffTime, String activeStatus, boolean locationComplete,
                                        String coordinateSource, String locationPrecision, Instant locationVerifiedAt, Instant updatedAt) {}

    /** What the India pincode directory says about the supplied pincode. status: INVALID_FORMAT, NOT_FOUND, FOUND or UNAVAILABLE (could not be checked). */
    public record PincodeCheck(String pincode, String status, String placeName, String district, String state, BigDecimal latitude, BigDecimal longitude, String source) {}

    /**
     * Outcome of verifying a location. valid = it may be ACTIVE. errors are blocking (field -> reason); warnings are advisory.
     * latitude/longitude/coordinateSource are the coordinates that will be stored when activated; locationPrecision says how exact they are
     * (PINCODE: pincode centre, no street address; ADDRESS: pincode centre, street address known; COORDINATES: administrator-supplied point).
     */
    public record LocationValidation(boolean valid, PincodeCheck pincode, BigDecimal latitude, BigDecimal longitude, String coordinateSource, String locationPrecision,
                                     Double distanceFromPincodeCentreKm, Map<String, String> errors, List<String> warnings) {}

    public record WarehouseLocationUpdateResult(WarehouseLocationView warehouse, LocationValidation validation) {}

    /** What shipping-service needs to plan a delivery: where stock of a SKU sits and how much of it is free. Never exposed publicly. */
    public record FulfilmentOption(String sku, String productId, String sellerId, String warehouseCode, int availableQuantity, WarehouseLocationView warehouse) {}
}
