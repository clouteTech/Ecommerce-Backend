package com.shop.shipping.api;

import com.shop.common.security.AuthUser;
import com.shop.shipping.domain.Entities.*;
import com.shop.shipping.service.ShippingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class ShippingController {
    public record CreateBody(@NotNull UUID fulfilmentId, @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{2,20}$") String carrier) {}
    public record EventBody(@NotBlank @Pattern(regexp = "PICKED_UP|IN_TRANSIT|OUT_FOR_DELIVERY|DELIVERED|FAILED_ATTEMPT") String status, @Size(max = 80) String location, @Size(max = 200) String note) {}
    public record CarrierBody(@NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{2,20}$") String code, @NotBlank @Size(min = 2, max = 80) String name, @NotBlank @Pattern(regexp = "^[A-Za-z]{2,6}$") String trackingPrefix, @Min(1) @Max(30) int estDays) {}
    public record CarrierUpdate(boolean active, @Min(1) @Max(30) Integer estDays) {}

    private final ShippingService svc;
    public ShippingController(ShippingService svc) { this.svc = svc; }

    @GetMapping("/api/track/{number}") public Map<String, Object> track(@PathVariable String number) { return svc.track(number); }

    @GetMapping("/api/seller/shipments") public ShippingService.PageResult<Shipment> sellerList(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) { return svc.sellerList(u, page, size); }
    @GetMapping("/api/seller/shipments/carriers") public List<Carrier> carriers() { return svc.activeCarriers(); }
    @PostMapping("/api/seller/shipments") @ResponseStatus(HttpStatus.CREATED) public ShippingService.ShipmentView create(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody CreateBody b) { return svc.create(u, b.fulfilmentId(), b.carrier()); }
    @GetMapping("/api/seller/shipments/{id}") public ShippingService.ShipmentView sellerOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.sellerOne(u, id); }
    @PostMapping("/api/seller/shipments/{id}/events") public ShippingService.ShipmentView advance(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody EventBody b) { return svc.advance(u, id, new ShippingService.EventInput(b.status(), b.location(), b.note())); }

    @GetMapping("/api/customer/shipments") public List<ShippingService.ShipmentView> forOrder(@AuthenticationPrincipal AuthUser u, @RequestParam UUID orderId) { return svc.forCustomerOrder(u, orderId); }

    @GetMapping("/api/admin/shipments") public ShippingService.PageResult<Shipment> adminList(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(required = false) String sellerId, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminList(u, status, sellerId, q, page, size); }
    @GetMapping("/api/admin/shipments/stats") public Map<String, Long> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
    @GetMapping("/api/admin/shipments/carriers") public List<Carrier> allCarriers(@AuthenticationPrincipal AuthUser u) { return svc.allCarriers(u); }
    @PostMapping("/api/admin/shipments/carriers") @ResponseStatus(HttpStatus.CREATED) public Carrier createCarrier(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody CarrierBody b) { return svc.createCarrier(u, b.code(), b.name(), b.trackingPrefix(), b.estDays()); }
    @PutMapping("/api/admin/shipments/carriers/{id}") public Carrier updateCarrier(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody CarrierUpdate b) { return svc.updateCarrier(u, id, b.active(), b.estDays()); }
    @GetMapping("/api/admin/shipments/{id}") public ShippingService.ShipmentView adminOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.adminOne(u, id); }
}
