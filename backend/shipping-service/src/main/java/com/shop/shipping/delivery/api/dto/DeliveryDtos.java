package com.shop.shipping.delivery.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Request and response contracts of the delivery-estimation APIs. */
public final class DeliveryDtos {
    private DeliveryDtos() {}

    public static final String PINCODE_REGEX = "^[1-9][0-9]{5}$";
    public static final String PINCODE_MESSAGE = "must be a 6-digit Indian PIN code (first digit 1-9)";
    public static final String SKU_REGEX = "^[A-Za-z0-9-]{3,40}$";
    public static final String METHOD_REGEX = "STANDARD|EXPRESS";

    // ------------------------------------------------------------------ requests
    public record ItemRequest(@NotBlank @Pattern(regexp = SKU_REGEX) String sku, @Min(1) @Max(1000) int quantity) {}

    public record ServiceabilityRequest(@NotBlank @Pattern(regexp = PINCODE_REGEX, message = PINCODE_MESSAGE) String pincode,
                                        @Pattern(regexp = METHOD_REGEX) String shippingMethod) {}

    public record EstimateRequest(@NotBlank @Pattern(regexp = PINCODE_REGEX, message = PINCODE_MESSAGE) String pincode,
                                  @NotEmpty @Size(max = 50) List<@Valid ItemRequest> items,
                                  @Pattern(regexp = METHOD_REGEX) String shippingMethod) {}

    /** sku: the variant chosen on the product page; when absent every variant of the product is estimated. */
    public record ProductEstimateRequest(@NotBlank @Pattern(regexp = PINCODE_REGEX, message = PINCODE_MESSAGE) String pincode,
                                         @Pattern(regexp = SKU_REGEX) String sku, @Min(1) @Max(1000) Integer quantity,
                                         @Pattern(regexp = METHOD_REGEX) String shippingMethod) {}

    public record OrderEstimateRequest(@Pattern(regexp = METHOD_REGEX) String shippingMethod) {}

    // ------------------------------------------------------------------ responses
    /** INVALID_PINCODE: well-formed but not a real Indian pincode. NOT_SERVICEABLE: real, but the network does not deliver there. */
    public enum PincodeStatus { INVALID_PINCODE, NOT_SERVICEABLE, SERVICEABLE }

    public enum LineStatus { DELIVERABLE, OUT_OF_STOCK, INSUFFICIENT_STOCK, UNKNOWN_SKU, LOCATION_UNAVAILABLE }

    public record Destination(String pincode, String placeName, String district, String state) {}

    /**
     * Internal: what the pincode directory knows about one pincode (used by inventory-service to verify warehouse locations).
     * status: INVALID_FORMAT, NOT_FOUND or FOUND; latitude/longitude are the pincode's centroid; source names the dataset or provider.
     */
    public record PincodeLookupResponse(String pincode, String status, String placeName, String district, String state,
                                        BigDecimal latitude, BigDecimal longitude, String source) {}

    public record ServiceabilityResponse(String pincode, boolean valid, boolean serviceable, PincodeStatus status, String message, Destination destination,
                                         boolean codAvailable, boolean expressAvailable, List<String> carriers) {}

    /** One requested SKU. Warehouse fields name the city only; street addresses are never exposed to shoppers. */
    public record LineEstimate(String sku, int quantity, LineStatus status, String message, String warehouseCode, String warehouseCity, String warehouseState,
                               BigDecimal distanceKm, Integer processingDays, Integer minDeliveryDays, Integer maxDeliveryDays,
                               LocalDate estimatedDispatchDate, LocalDate estimatedDeliveryStart, LocalDate estimatedDeliveryEnd) {}

    /** Items leaving from one warehouse travel together; more than one group means a split shipment. */
    public record ShipmentGroup(String warehouseCode, String warehouseCity, List<String> skus, BigDecimal distanceKm,
                                LocalDate estimatedDeliveryStart, LocalDate estimatedDeliveryEnd) {}

    public record EstimateResponse(boolean serviceable, boolean deliverable, String pincode, PincodeStatus status, String message, Destination destination,
                                   String shippingMethod, String distanceBasis, Instant calculatedAt, List<LineEstimate> deliveryEstimates,
                                   List<ShipmentGroup> shipments, boolean splitShipment, LocalDate estimatedDeliveryStart, LocalDate estimatedDeliveryEnd,
                                   boolean codAvailable) {}

    // ------------------------------------------------------------------ internal (cart-service checkout)
    /** Warehouses to try for one SKU when reserving, nearest first. */
    public record AllocationPlanLine(String sku, List<String> preferredWarehouses) {}

    public record DeliveryPlanResponse(EstimateResponse estimate, List<AllocationPlanLine> plan) {}

    public record AllocatedItem(@NotBlank @Pattern(regexp = SKU_REGEX) String sku, @Min(1) @Max(1000) int quantity,
                                @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{1,30}$") String warehouseCode) {}

    public record QuoteRequest(@NotBlank @Size(max = 60) String orderRef, @NotNull UUID userId,
                               @NotBlank @Pattern(regexp = PINCODE_REGEX, message = PINCODE_MESSAGE) String pincode,
                               @NotEmpty @Size(max = 50) List<@Valid AllocatedItem> items, @Pattern(regexp = METHOD_REGEX) String shippingMethod) {}

    /** stored=false when no snapshot could be taken (e.g. a warehouse has no location yet); checkout then continues without a promise. */
    public record QuoteResponse(UUID estimateId, String orderRef, String status, boolean stored, EstimateResponse estimate) {}

    // ------------------------------------------------------------------ order delivery details
    public record TrackingEventView(String status, String note, String location, Instant at) {}
    public record ShipmentItemView(String sku, String title, int quantity) {}
    public record ShipmentDetail(UUID shipmentId, String carrier, String trackingNumber, String status, LocalDate estimatedDeliveryStart, LocalDate estimatedDelivery,
                                 Instant deliveredAt, List<ShipmentItemView> items, List<TrackingEventView> events) {}

    /** promised = the snapshot taken when the order was placed (null for orders placed before this feature or without one). */
    public record DeliveryDetailsResponse(UUID orderId, String orderNumber, String deliveryPincode, String estimateStatus, LocalDate estimatedDeliveryStart,
                                          LocalDate estimatedDeliveryEnd, boolean splitShipment, Instant promisedAt, EstimateResponse promised, List<ShipmentDetail> shipments) {}

    // ------------------------------------------------------------------ admin configuration
    public record RuleBand(@NotNull @DecimalMin("0.0") BigDecimal minKm, @DecimalMin("0.1") BigDecimal maxKm, @Min(0) @Max(30) int minDays, @Min(0) @Max(30) int maxDays) {}
    public record RulesReplaceRequest(@NotEmpty @Size(max = 20) List<@Valid RuleBand> bands) {}
    public record RuleView(UUID id, String shippingMethod, BigDecimal minKm, BigDecimal maxKm, int minDays, int maxDays, boolean active, Instant updatedAt) {}

    public record HolidayRequest(@NotNull LocalDate date, @NotBlank @Size(max = 100) String name, @Size(max = 60) String state) {}
    public record HolidayView(UUID id, LocalDate date, String name, String state, boolean active) {}

    public record ServiceabilityRuleRequest(boolean serviceable, boolean codAvailable, boolean expressAvailable,
                                            @Pattern(regexp = "^[A-Z0-9_,-]{0,200}$") String carrierCodes, @Min(0) @Max(10) int additionalTransitDays,
                                            @Size(max = 200) String notes) {}
    public record ServiceabilityRuleView(UUID id, String pincodePrefix, boolean serviceable, boolean codAvailable, boolean expressAvailable, String carrierCodes,
                                         int additionalTransitDays, String notes, Instant updatedAt) {}

    public record PincodeImportResult(int rowsRead, int pincodesImported, int rowsSkipped) {}
}
