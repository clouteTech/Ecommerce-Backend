package com.shop.customer.api;

import com.shop.common.security.AuthUser;
import com.shop.customer.domain.Entities.*;
import com.shop.customer.service.CustomerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
public class CustomerController {
    public record ProfileBody(@NotBlank @Size(min = 2, max = 120) String fullName, @Pattern(regexp = "^$|^\\+?[0-9]{10,15}$", message = "10-15 digits, optional +") String phone) {}
    public record PrefBody(boolean marketingEmail, boolean orderUpdates, boolean priceAlerts, @NotBlank @Pattern(regexp = "en|hi|ta|te|kn|ml") String language) {}
    public record AddressBody(@Size(max = 30) String label, @NotBlank @Size(min = 2, max = 120) String recipientName, @NotBlank @Pattern(regexp = "^\\+?[0-9]{10,15}$", message = "10-15 digits") String phone,
                              @NotBlank @Size(min = 3, max = 150) String line1, @Size(max = 150) String line2, @NotBlank @Size(max = 80) String city, @NotBlank @Size(max = 60) String state,
                              @NotBlank @Pattern(regexp = "^[1-9][0-9]{5}$", message = "6-digit PIN code") String postalCode, boolean makeDefault) {
        CustomerService.AddressInput in() { return new CustomerService.AddressInput(label, recipientName, phone, line1, line2, city, state, postalCode, makeDefault); }
    }
    public record WishBody(@NotBlank @Size(max = 40) String productId) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "ACTIVE|SUSPENDED|CLOSED") String status, @NotBlank @Size(min = 3, max = 300) String reason) {}

    private final CustomerService svc;
    public CustomerController(CustomerService svc) { this.svc = svc; }

    @GetMapping("/api/customer/profile") public Profile me(@AuthenticationPrincipal AuthUser u) { return svc.me(u); }
    @PutMapping("/api/customer/profile") public Profile update(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ProfileBody b) { return svc.updateProfile(u, b.fullName(), b.phone()); }
    @GetMapping("/api/customer/preferences") public Preferences prefs(@AuthenticationPrincipal AuthUser u) { return svc.preferences(u); }
    @PutMapping("/api/customer/preferences") public Preferences updatePrefs(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody PrefBody b) { return svc.updatePreferences(u, b.marketingEmail(), b.orderUpdates(), b.priceAlerts(), b.language()); }
    @GetMapping("/api/customer/activity") public CustomerService.PageResult<Activity> activity(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) { return svc.myActivity(u, page, size); }

    @GetMapping("/api/customer/addresses") public List<Address> addresses(@AuthenticationPrincipal AuthUser u) { return svc.addresses(u); }
    @PostMapping("/api/customer/addresses") @ResponseStatus(HttpStatus.CREATED) public Address add(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody AddressBody b) { return svc.addAddress(u, b.in()); }
    @PutMapping("/api/customer/addresses/{id}") public Address edit(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody AddressBody b) { return svc.updateAddress(u, id, b.in()); }
    @DeleteMapping("/api/customer/addresses/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { svc.deleteAddress(u, id); }

    @GetMapping("/api/customer/wishlist") public List<CustomerService.WishlistView> wishlist(@AuthenticationPrincipal AuthUser u) { return svc.wishlist(u); }
    @GetMapping("/api/customer/wishlist/ids") public Set<String> wishlistIds(@AuthenticationPrincipal AuthUser u) { return svc.wishlistIds(u); }
    @PostMapping("/api/customer/wishlist") @ResponseStatus(HttpStatus.CREATED) public WishlistItem addWish(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody WishBody b) { return svc.addWishlist(u, b.productId()); }
    @DeleteMapping("/api/customer/wishlist/{productId}") @ResponseStatus(HttpStatus.NO_CONTENT) public void removeWish(@AuthenticationPrincipal AuthUser u, @PathVariable String productId) { svc.removeWishlist(u, productId); }

    @GetMapping("/api/admin/customers")
    public CustomerService.PageResult<Profile> adminList(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminList(u, status, q, page, size); }
    @GetMapping("/api/admin/customers/stats") public Map<String, Object> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
    @GetMapping("/api/admin/customers/{id}") public Map<String, Object> detail(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.adminDetail(u, id); }
    @PatchMapping("/api/admin/customers/{id}/status") public Profile status(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.setStatus(u, id, b.status(), b.reason()); }

    // internal: checkout reads an address, but only for the customer it belongs to
    /** Notification service asks what a customer wants to receive. Customers without a profile yet get the defaults. */
    @GetMapping("/api/internal/customer/{userId}/preferences") public Preferences internalPrefs(@PathVariable UUID userId) { return svc.preferencesOfUser(userId); }
    @GetMapping("/api/internal/customer/{userId}/addresses/{addressId}") public Address internalAddress(@PathVariable UUID userId, @PathVariable UUID addressId) { return svc.addressForUser(userId, addressId); }
}
