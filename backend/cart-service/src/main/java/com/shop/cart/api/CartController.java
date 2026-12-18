package com.shop.cart.api;

import com.shop.cart.service.CartService;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.AbstractMap;
import java.util.List;
import java.util.UUID;

@RestController
public class CartController {
    public record AddBody(@NotBlank @Pattern(regexp = "^[A-Za-z0-9-]{3,40}$") String sku, @Min(1) @Max(100) int quantity) {}
    public record QtyBody(@Min(1) @Max(100) int quantity) {}
    public record CouponBody(@NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{4,30}$", message = "invalid coupon code") String code) {}
    public record MergeBody(@NotNull @Size(max = 50) List<@Valid AddBody> items) {}
    public record CheckoutBody(@NotNull UUID addressId) {}

    private final CartService svc;
    public CartController(CartService svc) { this.svc = svc; }

    @GetMapping("/api/customer/cart") public CartService.CartView cart(@AuthenticationPrincipal AuthUser u) { return svc.view(u); }
    @PostMapping("/api/customer/cart/items") public CartService.CartView add(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody AddBody b) { return svc.addItem(u, b.sku(), b.quantity()); }
    @PutMapping("/api/customer/cart/items/{id}") public CartService.CartView qty(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody QtyBody b) { return svc.setQuantity(u, id, b.quantity()); }
    @DeleteMapping("/api/customer/cart/items/{id}") public CartService.CartView remove(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.removeItem(u, id); }
    @DeleteMapping("/api/customer/cart") public CartService.CartView clear(@AuthenticationPrincipal AuthUser u) { return svc.clear(u); }
    @PostMapping("/api/customer/cart/merge") public CartService.CartView merge(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody MergeBody b) { return svc.merge(u, b.items().stream().map(i -> (java.util.Map.Entry<String, Integer>) new AbstractMap.SimpleEntry<>(i.sku(), i.quantity())).toList()); }
    @PutMapping("/api/customer/cart/coupon") public CartService.CartView coupon(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody CouponBody b) { return svc.applyCoupon(u, b.code()); }
    @DeleteMapping("/api/customer/cart/coupon") public CartService.CartView removeCoupon(@AuthenticationPrincipal AuthUser u) { return svc.removeCoupon(u); }

    @PostMapping("/api/customer/checkout") @ResponseStatus(HttpStatus.CREATED)
    public CartService.CheckoutView checkout(@AuthenticationPrincipal AuthUser u, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody CheckoutBody b) {
        if (key == null || key.length() < 8 || key.length() > 80) throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key header (8-80 chars) is required");
        return svc.checkout(u, b.addressId(), key);
    }
    @GetMapping("/api/customer/checkout/{id}") public CartService.CheckoutView getCheckout(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.getCheckout(u, id); }
    @PostMapping("/api/customer/checkout/{id}/cancel") public CartService.CheckoutView cancel(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.cancelCheckout(u, id); }

    // internal (order-service)
    @GetMapping("/api/internal/cart/checkout/{id}") public CartService.CheckoutView internalGet(@PathVariable UUID id) { return svc.internalGet(id); }
    @PostMapping("/api/internal/cart/checkout/{id}/complete") public CartService.CheckoutView complete(@PathVariable UUID id) { return svc.internalComplete(id); }
    @PostMapping("/api/internal/cart/checkout/{id}/cancel") public CartService.CheckoutView internalCancel(@PathVariable UUID id) { return svc.internalCancel(id); }
}
