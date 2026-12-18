package com.shop.inventory.api;

import com.shop.common.security.AuthUser;
import com.shop.inventory.service.InventoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class InventoryController {
    public record ReceiveBody(@NotBlank @Pattern(regexp = "^[A-Za-z0-9-]{3,40}$") String sku, @Pattern(regexp = "^[A-Za-z0-9_-]{0,30}$") String warehouse, @Min(1) @Max(1_000_000) int quantity, @Size(max = 100) String reference) {}
    public record AdjustBody(@Min(-1_000_000) @Max(1_000_000) int delta, @NotBlank @Size(min = 3, max = 100) String reason) {}
    public record ThresholdBody(@Min(0) @Max(100_000) int threshold) {}
    /** warehouses: optional preference order (nearest first, from shipping-service); stock elsewhere is still used when they cannot supply the line. */
    public record LineBody(@NotBlank String sku, @Min(1) @Max(1000) int quantity, @Size(max = 20) List<@Pattern(regexp = "^[A-Za-z0-9_-]{1,30}$") String> warehouses) {}
    public record ReserveBody(@NotBlank @Size(max = 60) String orderRef, @NotEmpty @Size(max = 100) List<@Valid LineBody> lines, @Min(1) @Max(1440) Integer ttlMinutes) {}
    public record RefBody(@NotBlank @Size(max = 60) String orderRef) {}
    public record RestoreBody(@NotBlank String sku, @Min(1) int quantity, @NotBlank @Size(max = 100) String reference) {}

    private final InventoryService svc;
    public InventoryController(InventoryService svc) { this.svc = svc; }

    // ---- public ----
    @GetMapping("/api/catalog/availability")
    public Map<String, InventoryService.Availability> availability(@RequestParam @Size(max = 2000) String skus) { return svc.availability(Arrays.stream(skus.split(",")).map(String::trim).filter(s -> !s.isEmpty()).limit(50).toList()); }

    // ---- seller ----
    @GetMapping("/api/seller/inventory")
    public InventoryService.PageResult<InventoryService.ItemView> list(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String q, @RequestParam(required = false) String warehouse,
            @RequestParam(defaultValue = "false") boolean lowOnly, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.ownList(u, q, warehouse, lowOnly, page, size); }
    @GetMapping("/api/seller/inventory/warehouses") public List<String> warehouses(@AuthenticationPrincipal AuthUser u) { return svc.ownWarehouses(u); }
    @GetMapping("/api/seller/inventory/summary") public Map<String, Object> summary(@AuthenticationPrincipal AuthUser u) { return svc.summary(svc.ownSeller(u)); }
    @PostMapping("/api/seller/inventory/receive") @ResponseStatus(HttpStatus.CREATED)
    public InventoryService.ItemView receive(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ReceiveBody b) { return svc.receive(u, b.sku(), b.warehouse(), b.quantity(), b.reference()); }
    @PostMapping("/api/seller/inventory/{id}/adjust")
    public InventoryService.ItemView adjust(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody AdjustBody b) { return svc.adjust(u, id, b.delta(), b.reason()); }
    @PutMapping("/api/seller/inventory/{id}/threshold")
    public InventoryService.ItemView threshold(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody ThresholdBody b) { return svc.setThreshold(u, id, b.threshold()); }
    @GetMapping("/api/seller/inventory/movements")
    public InventoryService.PageResult<Map<String, Object>> ownMovements(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) UUID itemId, @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) { return svc.movementsOf(svc.ownSeller(u), itemId, type, page, size); }

    // ---- admin / super admin (read-only monitoring) ----
    @GetMapping("/api/admin/inventory")
    public InventoryService.PageResult<InventoryService.ItemView> adminList(@RequestParam(required = false) String q, @RequestParam(required = false) String warehouse,
            @RequestParam(defaultValue = "false") boolean lowOnly, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.list(null, q, warehouse, lowOnly, page, size); }
    @GetMapping("/api/admin/inventory/warehouses") public List<String> adminWarehouses() { return svc.warehouses(null); }
    @GetMapping("/api/admin/inventory/summary") public Map<String, Object> adminSummary() { return svc.summary(null); }
    @GetMapping("/api/admin/inventory/movements")
    public InventoryService.PageResult<Map<String, Object>> adminMovements(@RequestParam(required = false) UUID itemId, @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) { return svc.movementsOf(null, itemId, type, page, size); }

    // ---- internal (cart / checkout / orders / shipping / returns) ----
    @PostMapping("/api/internal/inventory/reserve")
    public List<Map<String, Object>> reserve(@Valid @RequestBody ReserveBody b) { return svc.reserve(b.orderRef(), b.lines().stream().map(l -> new InventoryService.Line(l.sku(), l.quantity(), l.warehouses())).toList(), b.ttlMinutes()); }
    @PostMapping("/api/internal/inventory/confirm") public Map<String, Integer> confirm(@Valid @RequestBody RefBody b) { return Map.of("confirmed", svc.confirm(b.orderRef())); }
    @PostMapping("/api/internal/inventory/release") public Map<String, Integer> release(@Valid @RequestBody RefBody b) { return Map.of("released", svc.release(b.orderRef(), "RELEASED")); }
    @PostMapping("/api/internal/inventory/commit") public Map<String, Integer> commit(@Valid @RequestBody RefBody b) { return Map.of("committed", svc.commit(b.orderRef())); }
    @PostMapping("/api/internal/inventory/restore") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(@Valid @RequestBody RestoreBody b) { svc.restore(b.sku(), b.quantity(), b.reference()); }
    @GetMapping("/api/internal/inventory/availability") public Map<String, InventoryService.Availability> internalAvailability(@RequestParam String skus) { return svc.availability(Arrays.stream(skus.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList()); }
}
