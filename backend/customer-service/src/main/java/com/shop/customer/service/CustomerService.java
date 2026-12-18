package com.shop.customer.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.customer.domain.Entities.*;
import com.shop.customer.domain.repo.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class CustomerService {
    private static final int MAX_ADDRESSES = 10;
    private final ProfileRepository profiles; private final AddressRepository addresses; private final PreferencesRepository prefs; private final WishlistRepository wishlist; private final ActivityRepository activity;
    private final InternalClient authz, identity, catalog; private final com.shop.common.client.ConfigLookup config;

    public CustomerService(ProfileRepository profiles, AddressRepository addresses, PreferencesRepository prefs, WishlistRepository wishlist, ActivityRepository activity,
                           @Qualifier("authzClient") InternalClient authz, @Qualifier("identityClient") InternalClient identity, @Qualifier("catalogClient") InternalClient catalog, com.shop.common.client.ConfigLookup config) {
        this.config = config;
        this.profiles = profiles; this.addresses = addresses; this.prefs = prefs; this.wishlist = wishlist; this.activity = activity; this.authz = authz; this.identity = identity; this.catalog = catalog;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    record UserInfo(UUID userId, String email, String username, String userType, String status) {}
    public record Brief(String id, String title, String brand, String status, java.math.BigDecimal minPrice, String primaryImageId, String sellerId) {}
    public record WishlistView(String productId, Brief product, java.time.Instant addedAt) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}

    void require(AuthUser u, String permission, Map<String, Object> ctx) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", ctx), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }

    @Transactional
    void log(UUID customerId, String action, String detail, UUID actor) {
        Activity a = new Activity(); a.setId(UUID.randomUUID()); a.setCustomerId(customerId); a.setAction(action); a.setDetail(detail.length() > 300 ? detail.substring(0, 300) : detail); a.setActorUserId(actor); activity.save(a);
    }

    // ---- own profile (profile row is created on first use; the identity account already exists) ----
    @Transactional
    public Profile me(AuthUser u) {
        require(u, "MANAGE_OWN_PROFILE", Map.of());
        return profiles.findByUserId(u.userId()).orElseGet(() -> {
            UserInfo ui = identity.get("/api/internal/identity/users/" + u.userId(), UserInfo.class);
            Profile p = new Profile(); p.setId(UUID.randomUUID()); p.setUserId(u.userId()); p.setFullName(ui.username());
            try { p = profiles.saveAndFlush(p); } catch (DataIntegrityViolationException e) { return profiles.findByUserId(u.userId()).orElseThrow(); }
            log(p.getId(), "PROFILE_CREATED", "Customer profile created", u.userId());
            return p;
        });
    }

    Profile active(AuthUser u) {
        Profile p = me(u);
        if (!"ACTIVE".equals(p.getStatus())) throw ApiException.forbidden("CUSTOMER_" + p.getStatus(), "Your customer account is " + p.getStatus().toLowerCase());
        return p;
    }

    @Transactional
    public Profile updateProfile(AuthUser u, String fullName, String phone) {
        Profile p = active(u); p.setFullName(fullName.trim()); p.setPhone(phone == null || phone.isBlank() ? null : phone.trim());
        profiles.save(p); log(p.getId(), "PROFILE_UPDATED", "Name or phone updated", u.userId()); return p;
    }

    @Transactional
    public Preferences preferences(AuthUser u) {
        Profile p = me(u);
        return prefs.findById(p.getId()).orElseGet(() -> { Preferences x = new Preferences(); x.setCustomerId(p.getId()); return prefs.save(x); });
    }

    @Transactional
    public Preferences updatePreferences(AuthUser u, boolean marketing, boolean orderUpdates, boolean priceAlerts, String language) {
        Profile p = active(u); Preferences x = preferences(u);
        x.setMarketingEmail(marketing); x.setOrderUpdates(orderUpdates); x.setPriceAlerts(priceAlerts); x.setLanguage(language);
        prefs.save(x); log(p.getId(), "PREFERENCES_UPDATED", "Communication preferences changed", u.userId()); return x;
    }

    public Preferences preferencesOfUser(UUID userId) {
        return profiles.findByUserId(userId).flatMap(p -> prefs.findById(p.getId())).orElseGet(Preferences::new);
    }

    public PageResult<Activity> myActivity(AuthUser u, int page, int size) { return act(me(u).getId(), page, size); }
    PageResult<Activity> act(UUID id, int page, int size) {
        Page<Activity> p = activity.findByCustomerIdOrderByCreatedAtDesc(id, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    // ---- addresses ----
    public List<Address> addresses(AuthUser u) { return addresses.findByCustomerIdAndDeletedAtIsNullOrderByDefaultAddressDescCreatedAtAsc(me(u).getId()); }

    public record AddressInput(String label, String recipientName, String phone, String line1, String line2, String city, String state, String postalCode, boolean makeDefault) {}

    void fill(Address a, AddressInput in) {
        a.setLabel(in.label() == null || in.label().isBlank() ? "Home" : in.label().trim()); a.setRecipientName(in.recipientName().trim()); a.setPhone(in.phone().trim());
        a.setLine1(in.line1().trim()); a.setLine2(in.line2() == null || in.line2().isBlank() ? null : in.line2().trim()); a.setCity(in.city().trim()); a.setState(in.state().trim()); a.setPostalCode(in.postalCode().trim());
    }

    @Transactional
    public Address addAddress(AuthUser u, AddressInput in) {
        Profile p = active(u);
        long n = addresses.countByCustomerIdAndDeletedAtIsNull(p.getId());
        if (n >= MAX_ADDRESSES) throw ApiException.conflict("TOO_MANY_ADDRESSES", "You can save at most " + MAX_ADDRESSES + " addresses");
        Address a = new Address(); a.setId(UUID.randomUUID()); a.setCustomerId(p.getId()); fill(a, in);
        boolean first = n == 0; if (in.makeDefault() || first) clearDefault(p.getId());
        a.setDefaultAddress(in.makeDefault() || first);
        addresses.saveAndFlush(a); log(p.getId(), "ADDRESS_ADDED", "Added address " + a.getLabel(), u.userId()); return a;
    }

    void clearDefault(UUID customerId) { for (Address x : addresses.findByCustomerIdAndDeletedAtIsNullOrderByDefaultAddressDescCreatedAtAsc(customerId)) if (x.isDefaultAddress()) { x.setDefaultAddress(false); addresses.saveAndFlush(x); } }

    @Transactional
    public Address updateAddress(AuthUser u, UUID id, AddressInput in) {
        Profile p = active(u); Address a = addresses.findByIdAndCustomerIdAndDeletedAtIsNull(id, p.getId()).orElseThrow(() -> ApiException.notFound("ADDRESS_NOT_FOUND", "Address not found"));
        fill(a, in); if (in.makeDefault() && !a.isDefaultAddress()) { clearDefault(p.getId()); a.setDefaultAddress(true); }
        addresses.save(a); log(p.getId(), "ADDRESS_UPDATED", "Updated address " + a.getLabel(), u.userId()); return a;
    }

    @Transactional
    public void deleteAddress(AuthUser u, UUID id) {
        Profile p = active(u); Address a = addresses.findByIdAndCustomerIdAndDeletedAtIsNull(id, p.getId()).orElseThrow(() -> ApiException.notFound("ADDRESS_NOT_FOUND", "Address not found"));
        a.setDeletedAt(java.time.Instant.now()); boolean was = a.isDefaultAddress(); a.setDefaultAddress(false); addresses.saveAndFlush(a);
        if (was) addresses.findByCustomerIdAndDeletedAtIsNullOrderByDefaultAddressDescCreatedAtAsc(p.getId()).stream().findFirst().ifPresent(n -> { n.setDefaultAddress(true); addresses.save(n); });
        log(p.getId(), "ADDRESS_REMOVED", "Removed address " + a.getLabel(), u.userId());
    }

    /** Used by checkout: an address is only returned to the customer it belongs to. */
    public Address addressForUser(UUID userId, UUID addressId) {
        Profile p = profiles.findByUserId(userId).orElseThrow(() -> ApiException.notFound("ADDRESS_NOT_FOUND", "Address not found"));
        return addresses.findByIdAndCustomerIdAndDeletedAtIsNull(addressId, p.getId()).orElseThrow(() -> ApiException.notFound("ADDRESS_NOT_FOUND", "Address not found"));
    }

    // ---- wishlist ----
    public List<WishlistView> wishlist(AuthUser u) {
        Profile p = me(u); List<WishlistItem> items = wishlist.findByCustomerIdOrderByCreatedAtDesc(p.getId());
        if (items.isEmpty()) return List.of();
        Map<String, Brief> byId = new HashMap<>();
        try { for (Brief b : catalog.get("/api/internal/catalog/products?ids=" + String.join(",", items.stream().map(WishlistItem::getProductId).toList()), Brief[].class)) byId.put(b.id(), b); }
        catch (ApiException e) { throw e; }
        return items.stream().map(i -> new WishlistView(i.getProductId(), byId.get(i.getProductId()), i.getCreatedAt())).toList();
    }

    @Transactional
    public WishlistItem addWishlist(AuthUser u, String productId) {
        if (!config.flag("wishlist_enabled", null, true)) throw ApiException.conflict("WISHLIST_DISABLED", "The wishlist is temporarily switched off");
        Profile p = active(u);
        Brief[] found = catalog.get("/api/internal/catalog/products?ids=" + productId, Brief[].class);
        if (found.length == 0 || !"PUBLISHED".equals(found[0].status())) throw ApiException.notFound("PRODUCT_NOT_FOUND", "This product is not available");
        Optional<WishlistItem> ex = wishlist.findByCustomerIdAndProductId(p.getId(), productId);
        if (ex.isPresent()) return ex.get(); // idempotent
        if (wishlist.countByCustomerId(p.getId()) >= 200) throw ApiException.conflict("WISHLIST_FULL", "Your wishlist is full (200 items)");
        WishlistItem w = new WishlistItem(); w.setId(UUID.randomUUID()); w.setCustomerId(p.getId()); w.setProductId(productId); wishlist.save(w);
        log(p.getId(), "WISHLIST_ADDED", "Saved " + found[0].title(), u.userId()); return w;
    }

    @Transactional
    public void removeWishlist(AuthUser u, String productId) {
        Profile p = active(u);
        wishlist.findByCustomerIdAndProductId(p.getId(), productId).ifPresent(w -> { wishlist.delete(w); log(p.getId(), "WISHLIST_REMOVED", "Removed a saved product", u.userId()); });
    }

    public Set<String> wishlistIds(AuthUser u) { Set<String> s = new HashSet<>(); wishlist.findByCustomerIdOrderByCreatedAtDesc(me(u).getId()).forEach(i -> s.add(i.getProductId())); return s; }

    // ---- admin ----
    public record AdminRow(Profile profile, long addresses, long wishlist) {}

    public PageResult<Profile> adminList(AuthUser u, String status, String q, int page, int size) {
        require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER"));
        Page<Profile> p = profiles.search(status == null ? "" : status, q == null ? "" : q.trim(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), Sort.by("createdAt").descending()));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    public Map<String, Object> adminDetail(AuthUser u, UUID id) {
        require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER"));
        Profile p = profiles.findById(id).orElseThrow(() -> ApiException.notFound("CUSTOMER_NOT_FOUND", "Customer not found"));
        Map<String, Object> m = new LinkedHashMap<>(); m.put("profile", p);
        try { UserInfo ui = identity.get("/api/internal/identity/users/" + p.getUserId(), UserInfo.class); m.put("email", ui.email()); m.put("username", ui.username()); m.put("accountStatus", ui.status()); } catch (RuntimeException e) { m.put("email", null); }
        m.put("addresses", addresses.findByCustomerIdAndDeletedAtIsNullOrderByDefaultAddressDescCreatedAtAsc(id)); m.put("wishlistCount", wishlist.countByCustomerId(id)); m.put("activity", act(id, 0, 20).items());
        return m;
    }

    @Transactional
    public Profile setStatus(AuthUser u, UUID id, String status, String reason) {
        require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER"));
        Profile p = profiles.findById(id).orElseThrow(() -> ApiException.notFound("CUSTOMER_NOT_FOUND", "Customer not found"));
        if (p.getStatus().equals(status)) throw ApiException.conflict("NO_CHANGE", "The customer is already " + status.toLowerCase());
        if ("CLOSED".equals(p.getStatus())) throw ApiException.conflict("CLOSED", "A closed account cannot be changed");
        identity.post("/api/internal/identity/users/" + p.getUserId() + "/status", Map.of("status", "SUSPENDED".equals(status) || "CLOSED".equals(status) ? "SUSPENDED" : "ACTIVE"), Void.class); // identity first: it also ends the sessions
        String from = p.getStatus(); p.setStatus(status); profiles.save(p);
        log(id, "STATUS_" + status, from + " → " + status + ": " + reason.trim(), u.userId()); return p;
    }

    public Map<String, Object> stats(AuthUser u) {
        require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER"));
        Map<String, Object> m = new LinkedHashMap<>(); for (String s : List.of("ACTIVE", "SUSPENDED", "CLOSED")) m.put(s.toLowerCase(), profiles.countByStatus(s)); m.put("total", profiles.count()); return m;
    }
}
