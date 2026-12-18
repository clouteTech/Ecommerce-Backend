package com.shop.cart.api;

import com.shop.cart.service.CartService;
import com.shop.cart.service.GuestCartService;
import com.shop.common.security.AuthUser;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** The signed-out visitor's cart (Redis, keyed by the guest session) and the claim step that runs after sign-in. */
@RestController
public class GuestCartController {
    public record ClaimBody(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 64) String sessionKey) {}
    private final GuestCartService svc;
    public GuestCartController(GuestCartService svc) { this.svc = svc; }

    @GetMapping("/api/guest/cart") public GuestCartService.GuestCart get(@RequestHeader(value = "X-Guest-Session", required = false) String s) { return svc.view(s); }
    @PostMapping("/api/guest/cart/items") public GuestCartService.GuestCart add(@RequestHeader(value = "X-Guest-Session", required = false) String s, @Valid @RequestBody CartController.AddBody b) { return svc.add(s, b.sku(), b.quantity()); }
    @PutMapping("/api/guest/cart/items/{sku}") public GuestCartService.GuestCart qty(@RequestHeader(value = "X-Guest-Session", required = false) String s, @PathVariable String sku, @Valid @RequestBody CartController.QtyBody b) { return svc.setQuantity(s, sku, b.quantity()); }
    @DeleteMapping("/api/guest/cart/items/{sku}") public GuestCartService.GuestCart remove(@RequestHeader(value = "X-Guest-Session", required = false) String s, @PathVariable String sku) { return svc.remove(s, sku); }

    /** Customer only: merge the visitor's cart into mine. */
    @PostMapping("/api/customer/cart/claim") public CartService.CartView claim(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ClaimBody b) { return svc.claim(u, b.sessionKey()); }
}
