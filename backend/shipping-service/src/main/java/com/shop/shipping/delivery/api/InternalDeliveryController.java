package com.shop.shipping.delivery.api;

import com.shop.shipping.delivery.api.dto.DeliveryDtos.*;
import com.shop.shipping.delivery.service.DeliverySnapshotService;
import com.shop.shipping.delivery.service.PincodeDirectoryService;
import com.shop.shipping.delivery.service.PincodeDirectoryService.PincodeInfo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/** Service-to-service API used by cart-service during checkout. Internal key required; not routed by the gateway. */
@RestController
@RequestMapping("/api/internal/shipping")
public class InternalDeliveryController {
    private final DeliverySnapshotService snapshots; private final PincodeDirectoryService pincodes;
    public InternalDeliveryController(DeliverySnapshotService snapshots, PincodeDirectoryService pincodes) { this.snapshots = snapshots; this.pincodes = pincodes; }

    /** Before reserving: serviceability, stock and the nearest-first warehouse order per SKU. Reserves nothing. */
    @PostMapping("/delivery-plan")
    public DeliveryPlanResponse plan(@Valid @RequestBody EstimateRequest b) { return snapshots.plan(b.pincode(), b.items(), b.shippingMethod()); }

    /**
     * A pincode's verified place and centroid (directory first, then the configured geocoder; the answer is stored).
     * 503 PINCODE_LOOKUP_UNAVAILABLE when it cannot be verified right now: callers must not treat that as "not found".
     */
    @GetMapping("/pincodes/{pincode}")
    public PincodeLookupResponse pincode(@PathVariable String pincode) {
        if (!PincodeDirectoryService.wellFormed(pincode)) return new PincodeLookupResponse(pincode, "INVALID_FORMAT", null, null, null, null, null, null);
        PincodeInfo i = pincodes.resolve(pincode);
        if (!i.found()) return new PincodeLookupResponse(pincode, "NOT_FOUND", null, null, null, null, null, pincodes.sourceOf(pincode).orElse(null));
        return new PincodeLookupResponse(pincode, "FOUND", i.placeName(), i.district(), i.state(), scale(i.point().latitude()), scale(i.point().longitude()), pincodes.sourceOf(pincode).orElse(null));
    }
    private static BigDecimal scale(double d) { return BigDecimal.valueOf(d).setScale(6, RoundingMode.HALF_UP); }

    /** After reserving: final estimate for the reserved warehouses, stored as the order's snapshot (idempotent per orderRef). */
    @PostMapping("/delivery-quotes")
    public QuoteResponse quote(@Valid @RequestBody QuoteRequest b) { return snapshots.quote(b); }
}
