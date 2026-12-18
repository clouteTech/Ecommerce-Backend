package com.shop.inventory.api;

import com.shop.common.security.AuthUser;
import com.shop.inventory.api.dto.WarehouseDtos.FulfilmentOption;
import com.shop.inventory.api.dto.WarehouseDtos.LocationValidation;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationRequest;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationUpdateResult;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationView;
import com.shop.inventory.service.WarehouseLocationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;

/** Warehouse locations (admin, through the gateway) and fulfilment options (internal, for shipping-service). */
@RestController
@Validated
@Tag(name = "Warehouse locations", description = "Physical location of each warehouse code, verified against the India pincode directory before it is used for delivery estimates")
public class WarehouseLocationController {
    private final WarehouseLocationService svc;
    public WarehouseLocationController(WarehouseLocationService svc) { this.svc = svc; }

    // Request examples use <placeholders> on purpose: replace them with the warehouse's real details. A request sent unchanged fails validation.
    static final String DRAFT_EXAMPLE = """
            {
              "warehouseName": "<warehouse name>",
              "address": "<building, street, area>",
              "city": "<city>",
              "state": "<state>",
              "pincode": "<6-digit pincode>",
              "processingDays": 1,
              "cutoffTime": "14:00",
              "activeStatus": "PENDING_LOCATION"
            }""";
    static final String ACTIVATE_EXAMPLE = """
            {
              "warehouseName": "<warehouse name>",
              "address": "<building, street, area>",
              "city": "<city>",
              "state": "<state>",
              "pincode": "<6-digit pincode>",
              "processingDays": 1,
              "cutoffTime": "14:00",
              "activeStatus": "ACTIVE"
            }""";
    static final String ACTIVATE_PINCODE_ONLY_EXAMPLE = """
            {
              "city": "<city>",
              "state": "<state>",
              "pincode": "<6-digit pincode>",
              "processingDays": 1,
              "cutoffTime": "14:00",
              "activeStatus": "ACTIVE"
            }""";
    static final String ACTIVATE_WITH_COORDINATES_EXAMPLE = """
            {
              "warehouseName": "<warehouse name>",
              "address": "<building, street, area>",
              "city": "<city>",
              "state": "<state>",
              "pincode": "<6-digit pincode>",
              "latitude": "<latitude, e.g. from the site's map pin>",
              "longitude": "<longitude>",
              "processingDays": 1,
              "cutoffTime": "14:00",
              "activeStatus": "ACTIVE"
            }""";
    static final String INVALID_RESPONSE = """
            {
              "timestamp": "2026-12-17T08:00:00Z",
              "status": 422,
              "code": "WAREHOUSE_LOCATION_INVALID",
              "message": "The location is incomplete or does not match the pincode, so WH-MUM-01 was not changed",
              "fieldErrors": {
                "city": "is required to activate the warehouse",
                "state": "'Karnataka' does not match pincode 400001, which is in Maharashtra"
              }
            }""";

    @GetMapping("/api/admin/inventory/warehouse-locations")
    @Operation(summary = "List warehouse locations", security = @SecurityRequirement(name = "bearerAuth"))
    public List<WarehouseLocationView> list() { return svc.list(); }

    @GetMapping("/api/admin/inventory/warehouse-locations/{code}")
    @Operation(summary = "Get one warehouse location", security = @SecurityRequirement(name = "bearerAuth"))
    public WarehouseLocationView one(@Parameter(example = "WH-MUM-01") @PathVariable String code) { return svc.one(code); }

    @PutMapping("/api/admin/inventory/warehouse-locations/{code}")
    @Operation(summary = "Update a warehouse's location",
            description = """
                    Needs MANAGE_PLATFORM_CONFIG. Only existing warehouse codes (MAIN, WH-MUM-01, WH-DEL-01, ...) can be configured.
                    - activeStatus PENDING_LOCATION saves a draft: fields may be missing and the warehouse stays out of delivery estimates.
                    - activeStatus ACTIVE or INACTIVE: city, state and pincode are required; name and street address are optional. The pincode must exist in the India pincode directory, the state must be the pincode's state,
                      and latitude/longitude (optional) must be within the configured distance of the pincode's centre (default 25 km).
                      Without coordinates the pincode's centre is stored. locationPrecision records how exact the location is:
                      PINCODE (no street address, pincode centre), ADDRESS (street address, pincode centre) or COORDINATES (your own point).
                      If anything fails nothing is saved: 422 lists every problem.
                    Stock records (inventory_items) are never changed by this call.""",
            security = @SecurityRequirement(name = "bearerAuth"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(mediaType = "application/json",
                    schema = @Schema(implementation = WarehouseLocationRequest.class),
                    examples = {
                            @ExampleObject(name = "Save a draft (stays PENDING_LOCATION)", value = DRAFT_EXAMPLE),
                            @ExampleObject(name = "Activate using the pincode centre", value = ACTIVATE_EXAMPLE),
                            @ExampleObject(name = "Activate with pincode only (approximate, precision PINCODE)", value = ACTIVATE_PINCODE_ONLY_EXAMPLE),
                            @ExampleObject(name = "Activate with the warehouse's own coordinates", value = ACTIVATE_WITH_COORDINATES_EXAMPLE)})),
            responses = {
                    @ApiResponse(responseCode = "200", description = "Saved; the body has the warehouse and the validation report (errors are empty when ACTIVE)"),
                    @ApiResponse(responseCode = "400", description = "Malformed request (bad pincode format, latitude without longitude, unknown status)"),
                    @ApiResponse(responseCode = "403", description = "Missing MANAGE_PLATFORM_CONFIG"),
                    @ApiResponse(responseCode = "404", description = "No warehouse has this code"),
                    @ApiResponse(responseCode = "422", description = "Activation refused; nothing saved",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(name = "Invalid location", value = INVALID_RESPONSE))),
                    @ApiResponse(responseCode = "503", description = "The pincode directory could not be reached; nothing saved")})
    public WarehouseLocationUpdateResult upsert(@AuthenticationPrincipal AuthUser u, @Parameter(example = "WH-MUM-01") @PathVariable String code,
                                                @Valid @RequestBody WarehouseLocationRequest body) { return svc.upsert(u, code, body); }

    @PostMapping("/api/admin/inventory/warehouse-locations/{code}/validate")
    @Operation(summary = "Check a location without saving it",
            description = "Runs the same verification as activation and returns the report (valid, the pincode's directory entry, coordinates that would be stored, errors, warnings). Nothing is saved.",
            security = @SecurityRequirement(name = "bearerAuth"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(mediaType = "application/json",
                    schema = @Schema(implementation = WarehouseLocationRequest.class),
                    examples = @ExampleObject(name = "Check before activating", value = ACTIVATE_EXAMPLE))))
    public LocationValidation validate(@AuthenticationPrincipal AuthUser u, @Parameter(example = "WH-MUM-01") @PathVariable String code,
                                       @Valid @RequestBody WarehouseLocationRequest body) { return svc.validate(u, code, body); }

    @GetMapping("/api/internal/inventory/warehouse-locations")
    @Operation(hidden = true)
    public List<WarehouseLocationView> internalList() { return svc.list(); }

    @GetMapping("/api/internal/inventory/fulfilment-options")
    @Operation(hidden = true)
    public List<FulfilmentOption> fulfilmentOptions(@RequestParam(required = false) @Size(max = 4000) String skus, @RequestParam(required = false) @Size(max = 60) String productId) {
        return svc.fulfilmentOptions(skus == null ? List.of() : Arrays.stream(skus.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList(), productId);
    }
}
