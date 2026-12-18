package com.shop.order.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.order.domain.Entities.Order;
import com.shop.order.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
public class OrderController {
    public record CreateBody(@NotNull UUID checkoutId, @NotBlank @Pattern(regexp = "ONLINE|COD") String paymentMethod) {}
    public record CancelBody(@NotBlank @Size(min = 3, max = 300) String reason) {}
    public record StepBody(@NotBlank @Pattern(regexp = "PROCESSING|PACKED") String status) {}
    public record PaymentResultBody(@NotBlank @Pattern(regexp = "SUCCESS|FAILED") String status, @NotBlank String paymentId) {}
    public record FulfilmentBody(@NotBlank @Pattern(regexp = "SHIPPED|DELIVERED") String status) {}

    private final OrderService svc;
    public OrderController(OrderService svc) { this.svc = svc; }

    // customer
    @PostMapping("/api/customer/orders") @ResponseStatus(HttpStatus.CREATED)
    public OrderService.OrderView create(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody CreateBody b) { return svc.create(u, b.checkoutId(), b.paymentMethod()); }
    @GetMapping("/api/customer/orders") public OrderService.PageResult<Order> mine(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) { return svc.myOrders(u, page, size); }
    @GetMapping("/api/customer/orders/{id}") public OrderService.OrderView mineOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.myOrder(u, id); }
    @PostMapping("/api/customer/orders/{id}/cancel") public OrderService.OrderView cancel(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody CancelBody b) { return svc.cancel(u, id, b.reason()); }

    // seller
    @GetMapping("/api/seller/orders") public OrderService.PageResult<OrderService.SellerOrderView> sellerOrders(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) { return svc.sellerOrders(u, status, page, size); }
    @GetMapping("/api/seller/orders/stats") public Map<String, Long> sellerStats(@AuthenticationPrincipal AuthUser u) { return svc.sellerStats(u); }
    @GetMapping("/api/seller/orders/{id}") public OrderService.SellerOrderView sellerOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.sellerOrder(u, id); }
    @PostMapping("/api/seller/orders/{id}/status") public OrderService.SellerOrderView advance(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StepBody b) { return svc.sellerAdvance(u, id, b.status()); }

    // admin / super admin (read-only monitoring)
    @GetMapping("/api/admin/orders") public OrderService.PageResult<Order> adminList(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminList(u, status, q, page, size); }
    @GetMapping("/api/admin/orders/analytics") public Map<String, Object> analytics(@AuthenticationPrincipal AuthUser u) { return svc.analytics(u); }
    @GetMapping("/api/admin/orders/{id}") public OrderService.OrderView adminOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.adminOrder(u, id); }

    // internal
    @GetMapping("/api/internal/orders/{id}") public OrderService.OrderView internalOne(@PathVariable UUID id) { return svc.internalOrder(id); }
    @PostMapping("/api/internal/orders/{id}/payment-result") public OrderService.OrderView paymentResult(@PathVariable UUID id, @Valid @RequestBody PaymentResultBody b) { return svc.paymentResult(id, b.status(), b.paymentId()); }
    @GetMapping("/api/internal/orders/verified-purchase") public Map<String, Boolean> verified(@RequestParam UUID userId, @RequestParam String productId) { return Map.of("verified", svc.verifiedPurchase(userId, productId)); }
    @GetMapping("/api/internal/orders/delivered-items") public java.util.List<Map<String, Object>> deliveredItems(@RequestParam java.time.Instant from, @RequestParam java.time.Instant to) { return svc.deliveredItems(from, to); }
    @PostMapping("/api/internal/orders/{id}/mark-returned") @ResponseStatus(HttpStatus.NO_CONTENT) public void markReturned(@PathVariable UUID id) { svc.markReturned(id); }
    @PostMapping("/api/internal/orders/{id}/payment-retry") @ResponseStatus(HttpStatus.NO_CONTENT) public void retry(@PathVariable UUID id) { svc.paymentRetrying(id); }
    @PostMapping("/api/internal/orders/fulfilments/{id}/status") public OrderService.SellerOrderView fulfil(@PathVariable UUID id, @Valid @RequestBody FulfilmentBody b) { return svc.internalFulfilment(id, b.status()); }
    @GetMapping("/api/internal/orders/fulfilments/{id}") public OrderService.SellerOrderView internalFulfilment(@PathVariable UUID id) { return svc.internalFulfilmentView(id); }
}
