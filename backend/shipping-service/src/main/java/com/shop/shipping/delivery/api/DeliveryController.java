package com.shop.shipping.delivery.api;

import com.shop.common.security.AuthUser;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.*;
import com.shop.shipping.delivery.service.DeliveryEstimationService;
import com.shop.shipping.delivery.service.DeliverySnapshotService;
import com.shop.shipping.delivery.service.PincodeServiceabilityService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * Delivery estimation for shoppers. Serviceability and estimates are open to guests (product page, guest cart); they only read data and
 * reserve nothing. Order endpoints need a signed-in owner of the order, or an administrator with VIEW_ORDERS.
 */
@RestController
@Validated
@RequestMapping("/api/shipping")
public class DeliveryController {
    private final PincodeServiceabilityService serviceability; private final DeliveryEstimationService estimator; private final DeliverySnapshotService snapshots;

    public DeliveryController(PincodeServiceabilityService serviceability, DeliveryEstimationService estimator, DeliverySnapshotService snapshots) {
        this.serviceability = serviceability; this.estimator = estimator; this.snapshots = snapshots;
    }

    /** API 1: is this a real pincode, and do we deliver there? */
    @PostMapping("/serviceability")
    public ServiceabilityResponse serviceability(@Valid @RequestBody ServiceabilityRequest b) { return serviceability.response(serviceability.check(b.pincode(), b.shippingMethod())); }

    /** API 2: delivery estimate for a list of SKUs (cart, checkout before payment). */
    @PostMapping("/estimate")
    public EstimateResponse estimate(@Valid @RequestBody EstimateRequest b) {
        return estimator.estimate(b.pincode(), b.items().stream().map(i -> new DeliveryEstimationService.Item(i.sku(), i.quantity(), null)).toList(), b.shippingMethod()).response();
    }

    /** API 3: delivery estimate on the product page (one variant, or every variant of the product). */
    @PostMapping("/products/{productId}/delivery-estimate")
    public EstimateResponse product(@PathVariable @Pattern(regexp = "^[A-Za-z0-9-]{1,60}$") String productId, @Valid @RequestBody ProductEstimateRequest b) {
        return estimator.estimateForProduct(productId, b.pincode(), b.sku(), b.quantity(), b.shippingMethod()).response();
    }

    /** API 4: recalculate an order's estimate with today's rules (the stored promise does not change). */
    @PostMapping("/orders/{orderId}/estimate")
    public EstimateResponse orderEstimate(@AuthenticationPrincipal AuthUser u, @PathVariable UUID orderId, @Valid @RequestBody(required = false) OrderEstimateRequest b) {
        return snapshots.recalculateForOrder(u, orderId, b == null ? null : b.shippingMethod());
    }

    /** API 5: promised delivery window, shipments and tracking for an order. */
    @GetMapping("/orders/{orderId}/delivery-details")
    public DeliveryDetailsResponse details(@AuthenticationPrincipal AuthUser u, @PathVariable UUID orderId) { return snapshots.details(u, orderId); }
}
