package com.shop.cart.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.cart.config.AppProps;
import com.shop.cart.domain.Entities.*;
import com.shop.cart.domain.repo.*;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Cart + checkout. The browser never supplies a price: every figure is recomputed from catalogue, pricing and inventory on each call. */
@Service
public class CartService {
    private static final Logger log = LoggerFactory.getLogger(CartService.class);
    private final com.shop.common.client.ConfigLookup config; private final DeliveryCheck delivery;
    private final CartRepository carts; private final ItemRepository items; private final CheckoutRepository checkouts;
    private final InternalClient authz, catalog, inventory, pricing, customer; private final AppProps props; private final ObjectMapper json; private final StringRedisTemplate redis;

    public CartService(CartRepository carts, ItemRepository items, CheckoutRepository checkouts, @Qualifier("authzClient") InternalClient authz, @Qualifier("catalogClient") InternalClient catalog,
                       @Qualifier("inventoryClient") InternalClient inventory, @Qualifier("pricingClient") InternalClient pricing, @Qualifier("customerClient") InternalClient customer,
                       AppProps props, ObjectMapper json, StringRedisTemplate redis, com.shop.common.client.ConfigLookup config, DeliveryCheck delivery) {
        this.config = config; this.delivery = delivery;
        this.carts = carts; this.items = items; this.checkouts = checkouts; this.authz = authz; this.catalog = catalog; this.inventory = inventory; this.pricing = pricing; this.customer = customer; this.props = props; this.json = json; this.redis = redis;
    }

    // ---- downstream shapes ----
    record Decision(boolean allowed, String reason, String policy) {}
    record SkuInfo(String sku, String variantId, String productId, String productTitle, String sellerId, String categoryId, String productStatus, String variantStatus, BigDecimal price, String currency, String primaryImageId, Map<String, String> attributes, String taxClass) {}
    record Avail(int available, boolean inStock) {}
    record ConsentStatus(boolean termsAccepted, boolean privacyAccepted, boolean marketingGranted) {}
    record QLine(String sku, String productId, String categoryId, String sellerId, BigDecimal unitPrice, int quantity) {}
    record PLine(String sku, BigDecimal unitPrice, BigDecimal promoDiscountPerUnit, String promotionId, String promotionName, int quantity, BigDecimal lineAfterPromotion, BigDecimal couponShare, BigDecimal lineTotal) {}
    record Quote(List<PLine> lines, BigDecimal subtotal, BigDecimal promotionDiscount, BigDecimal couponDiscount, BigDecimal total, String couponCode) {}

    // ---- views ----
    public record LineView(String itemId, String sku, String productId, String productTitle, String sellerId, String imageId, Map<String, String> attributes, int quantity, BigDecimal unitPrice, BigDecimal priceAtAdd,
                           BigDecimal promoDiscountPerUnit, String promotionName, BigDecimal couponShare, BigDecimal lineTotal, int available, List<String> problems, String taxClass) {}
    public record CartView(UUID cartId, List<LineView> lines, BigDecimal subtotal, BigDecimal promotionDiscount, BigDecimal couponDiscount, BigDecimal shipping, BigDecimal total, String couponCode, String couponMessage,
                           boolean checkoutReady, int itemCount) {}

    void require(AuthUser u) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "PLACE_ORDER", "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the PLACE_ORDER permission");
    }

    @Transactional
    public Cart cart(AuthUser u) {
        require(u);
        Cart c = carts.findByUserIdAndStatus(u.userId(), "ACTIVE").orElse(null);
        if (c != null && c.getExpiresAt().isBefore(Instant.now())) { c.setStatus("EXPIRED"); carts.saveAndFlush(c); c = null; }
        if (c == null) {
            c = new Cart(); c.setId(UUID.randomUUID()); c.setUserId(u.userId()); c.setExpiresAt(Instant.now().plus(props.cartTtlDays(), ChronoUnit.DAYS));
            try { c = carts.saveAndFlush(c); } catch (DataIntegrityViolationException e) { c = carts.findByUserIdAndStatus(u.userId(), "ACTIVE").orElseThrow(); }
        }
        return c;
    }

    void touch(Cart c) { c.setExpiresAt(Instant.now().plus(props.cartTtlDays(), ChronoUnit.DAYS)); carts.save(c); }

    Map<String, SkuInfo> skuInfo(Collection<String> skus) {
        if (skus.isEmpty()) return Map.of();
        Map<String, SkuInfo> m = new HashMap<>();
        for (SkuInfo s : catalog.get("/api/internal/catalog/skus?skus=" + String.join(",", skus), SkuInfo[].class)) m.put(s.sku(), s);
        return m;
    }

    Map<String, Avail> availability(Collection<String> skus) {
        if (skus.isEmpty()) return Map.of();
        try { @SuppressWarnings("unchecked") Map<String, Map<String, Object>> raw = inventory.get("/api/internal/inventory/availability?skus=" + String.join(",", skus), Map.class);
            Map<String, Avail> m = new HashMap<>(); raw.forEach((k, v) -> m.put(k, new Avail(((Number) v.get("available")).intValue(), (Boolean) v.get("inStock")))); return m;
        } catch (ApiException e) { throw e; }
    }

    static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }

    public CartView view(AuthUser u) { return price(cart(u), true); }

    /** Recomputes everything from live data. */
    CartView price(Cart cart, boolean persistCouponFix) {
        List<Item> its = items.findByCartIdOrderByUpdatedAtAsc(cart.getId());
        List<String> skus = its.stream().map(Item::getSku).toList();
        Map<String, SkuInfo> info = skuInfo(skus); Map<String, Avail> av = availability(skus);
        List<Item> buyable = new ArrayList<>(); Map<String, List<String>> problems = new HashMap<>();
        for (Item i : its) {
            SkuInfo s = info.get(i.getSku()); List<String> pr = new ArrayList<>(); Avail a = av.get(i.getSku());
            if (s == null || !"PUBLISHED".equals(s.productStatus()) || !"ACTIVE".equals(s.variantStatus()) || s.price() == null) pr.add("UNAVAILABLE");
            else {
                if (a == null || !a.inStock()) pr.add("OUT_OF_STOCK"); else if (a.available() < i.getQuantity()) pr.add("INSUFFICIENT_STOCK");
                if (i.getPriceAtAdd().compareTo(s.price()) != 0) pr.add("PRICE_CHANGED");
                buyable.add(i);
            }
            problems.put(i.getSku(), pr);
        }
        Quote q = null; String couponMsg = null; String coupon = cart.getCouponCode();
        List<Item> quotable = buyable.stream().filter(i -> !problems.get(i.getSku()).contains("OUT_OF_STOCK")).toList();
        if (!quotable.isEmpty()) {
            for (int attempt = 0; attempt < 2 && q == null; attempt++) {
                try { q = pricing.post("/api/internal/pricing/quote", quoteBody(cart.getUserId(), coupon, quotable, info), Quote.class); }
                catch (ApiException e) {
                    if (coupon != null && e.code().startsWith("COUPON_")) { couponMsg = e.getMessage(); coupon = null; if (persistCouponFix) { cart.setCouponCode(null); carts.save(cart); } } else throw e;
                }
            }
        } else if (coupon != null) couponMsg = null;
        Map<String, PLine> pl = new HashMap<>(); if (q != null) q.lines().forEach(l -> pl.put(l.sku(), l));
        List<LineView> lines = new ArrayList<>(); Map<String, BigDecimal> sellerTotals = new HashMap<>(); boolean ready = !its.isEmpty(); int count = 0;
        for (Item i : its) {
            SkuInfo s = info.get(i.getSku()); PLine p = pl.get(i.getSku()); List<String> pr = problems.get(i.getSku());
            BigDecimal unit = s != null && s.price() != null ? s.price() : i.getPriceAtAdd();
            BigDecimal lineTotal = p != null ? p.lineTotal() : money(unit.multiply(BigDecimal.valueOf(i.getQuantity())));
            if (p != null) sellerTotals.merge(i.getSellerId(), p.lineTotal(), BigDecimal::add);
            if (pr.stream().anyMatch(x -> !x.equals("PRICE_CHANGED"))) ready = false;
            count += i.getQuantity();
            lines.add(new LineView(i.getId().toString(), i.getSku(), i.getProductId(), s == null ? i.getSku() : s.productTitle(), i.getSellerId(), s == null ? null : s.primaryImageId(), s == null ? Map.of() : s.attributes(), i.getQuantity(), money(unit), i.getPriceAtAdd(),
                    p == null ? BigDecimal.ZERO : p.promoDiscountPerUnit(), p == null ? null : p.promotionName(), p == null ? BigDecimal.ZERO : p.couponShare(), lineTotal, av.containsKey(i.getSku()) ? av.get(i.getSku()).available() : 0, pr, s == null || s.taxClass() == null ? "STANDARD" : s.taxClass()));
        }
        BigDecimal shipping = shipping(sellerTotals);
        BigDecimal sub = q == null ? BigDecimal.ZERO : q.subtotal(), promo = q == null ? BigDecimal.ZERO : q.promotionDiscount(), coup = q == null ? BigDecimal.ZERO : q.couponDiscount(), tot = q == null ? BigDecimal.ZERO : q.total();
        return new CartView(cart.getId(), lines, sub, promo, coup, shipping, money(tot.add(shipping)), coupon, couponMsg, ready, count);
    }

    Map<String, Object> quoteBody(UUID userId, String coupon, List<Item> its, Map<String, SkuInfo> info) {
        List<Map<String, Object>> ls = new ArrayList<>();
        for (Item i : its) { SkuInfo s = info.get(i.getSku()); Map<String, Object> l = new LinkedHashMap<>(); l.put("sku", i.getSku()); l.put("productId", s.productId()); l.put("categoryId", s.categoryId()); l.put("sellerId", s.sellerId()); l.put("unitPrice", s.price()); l.put("quantity", i.getQuantity()); ls.add(l); }
        Map<String, Object> b = new LinkedHashMap<>(); b.put("userId", userId); b.put("couponCode", coupon); b.put("lines", ls); return b;
    }

    /** One flat fee per seller shipment, waived when that seller's items (after discounts) reach the threshold. */
    BigDecimal shipping(Map<String, BigDecimal> perSeller) {
        BigDecimal fee = BigDecimal.ZERO, threshold = config.decimal("shipping.free_threshold", props.freeShippingThreshold()), perParcel = config.decimal("shipping.fee_per_seller", props.shippingFeePerSeller());
        for (BigDecimal t : perSeller.values()) if (t.compareTo(threshold) < 0) fee = fee.add(perParcel);
        return money(fee);
    }

    // ---- mutations ----
    @Transactional
    public CartView addItem(AuthUser u, String skuIn, int qty) {
        Cart c = cart(u); String sku = skuIn.trim().toUpperCase();
        SkuInfo s = skuInfo(List.of(sku)).get(sku);
        if (s == null || !"PUBLISHED".equals(s.productStatus()) || !"ACTIVE".equals(s.variantStatus()) || s.price() == null) throw ApiException.notFound("SKU_UNAVAILABLE", "This product is not available");
        Item it = items.findByCartIdAndSku(c.getId(), sku).orElse(null);
        int target = (it == null ? 0 : it.getQuantity()) + qty;
        int maxQty = config.integer("cart.max_qty_per_sku", props.maxQtyPerSku());
        if (target > maxQty) throw ApiException.badRequest("QUANTITY_LIMIT", "You can buy at most " + maxQty + " of one item");
        Avail a = availability(List.of(sku)).get(sku);
        if (a == null || !a.inStock()) throw ApiException.conflict("OUT_OF_STOCK", "This item is out of stock");
        if (a.available() < target) throw ApiException.conflict("INSUFFICIENT_STOCK", "Only " + a.available() + " left in stock");
        if (it == null) { it = new Item(); it.setId(UUID.randomUUID()); it.setCartId(c.getId()); it.setSku(sku); it.setProductId(s.productId()); it.setSellerId(s.sellerId()); }
        it.setQuantity(target); it.setPriceAtAdd(s.price()); items.save(it); touch(c);
        return price(c, true);
    }

    @Transactional
    public CartView setQuantity(AuthUser u, UUID itemId, int qty) {
        Cart c = cart(u); Item it = items.findByIdAndCartId(itemId, c.getId()).orElseThrow(() -> ApiException.notFound("ITEM_NOT_FOUND", "Cart item not found"));
        if (qty > props.maxQtyPerSku()) throw ApiException.badRequest("QUANTITY_LIMIT", "You can buy at most " + props.maxQtyPerSku() + " of one item");
        Avail a = availability(List.of(it.getSku())).get(it.getSku());
        if (a == null || a.available() < qty) throw ApiException.conflict("INSUFFICIENT_STOCK", "Only " + (a == null ? 0 : a.available()) + " left in stock");
        it.setQuantity(qty); items.save(it); touch(c); return price(c, true);
    }

    @Transactional
    public CartView removeItem(AuthUser u, UUID itemId) {
        Cart c = cart(u); Item it = items.findByIdAndCartId(itemId, c.getId()).orElseThrow(() -> ApiException.notFound("ITEM_NOT_FOUND", "Cart item not found"));
        items.delete(it); touch(c); return price(c, true);
    }

    @Transactional
    public CartView clear(AuthUser u) { Cart c = cart(u); items.deleteByCartId(c.getId()); c.setCouponCode(null); touch(c); return price(c, true); }

    /** Guest cart from the browser is merged after sign-in; unavailable items are skipped, never failing the whole merge. */
    @Transactional
    public CartView merge(AuthUser u, List<Map.Entry<String, Integer>> guest) {
        Cart c = cart(u);
        for (var e : guest) {
            try { String sku = e.getKey().trim().toUpperCase(); int qty = Math.max(1, Math.min(e.getValue(), props.maxQtyPerSku()));
                Item ex = items.findByCartIdAndSku(c.getId(), sku).orElse(null); if (ex != null) qty = Math.min(props.maxQtyPerSku(), ex.getQuantity() + qty) - ex.getQuantity();
                if (qty > 0) addItem(u, sku, qty);
            } catch (ApiException ex) { log.info("Guest cart item {} skipped: {}", e.getKey(), ex.getMessage()); }
        }
        return price(c, true);
    }

    @Transactional
    public CartView applyCoupon(AuthUser u, String code) {
        Cart c = cart(u); c.setCouponCode(code.trim().toUpperCase()); carts.save(c);
        CartView v = price(c, false);
        if (v.couponCode() == null) { c.setCouponCode(null); carts.save(c); throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "COUPON_REJECTED", v.couponMessage() == null ? "This coupon cannot be applied" : v.couponMessage()); }
        return v;
    }

    @Transactional
    public CartView removeCoupon(AuthUser u) { Cart c = cart(u); c.setCouponCode(null); carts.save(c); return price(c, true); }

    // ---- checkout ----
    public record CheckoutView(UUID id, String orderRef, String status, BigDecimal total, Instant expiresAt, Object snapshot) {}

    CheckoutView co(Checkout k) {
        try { return new CheckoutView(k.getId(), k.getOrderRef(), k.getStatus(), k.getTotal(), k.getExpiresAt(), json.readTree(k.getSnapshot())); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public CheckoutView checkout(AuthUser u, UUID addressId, String idempotencyKey) {
        if (config.flag("terms_required_at_checkout", null, true)) {   // PDF step 16: the latest terms and privacy policy must be accepted before an order is placed
            ConsentStatus cs = customer.get("/api/internal/customer/" + u.userId() + "/consents/status", ConsentStatus.class);
            if (cs == null || !cs.termsAccepted() || !cs.privacyAccepted()) throw ApiException.conflict("CONSENT_REQUIRED", "Please accept the latest terms and privacy policy to place your order");
        }
        require(u);
        Optional<Checkout> prior = checkouts.findByUserIdAndIdempotencyKey(u.userId(), idempotencyKey);
        if (prior.isPresent()) return co(prior.get());
        String lockKey = "checkout:lock:" + u.userId(); boolean locked = false;
        try { Boolean ok = redis.opsForValue().setIfAbsent(lockKey, "1", Duration.ofSeconds(30)); if (Boolean.FALSE.equals(ok)) throw ApiException.conflict("CHECKOUT_IN_PROGRESS", "Another checkout is already being processed for your account"); locked = Boolean.TRUE.equals(ok); }
        catch (ApiException e) { throw e; } catch (RuntimeException e) { log.warn("Redis lock unavailable, relying on database uniqueness: {}", e.getMessage()); }
        try { return doCheckout(u, addressId, idempotencyKey); }
        finally { if (locked) try { redis.delete(lockKey); } catch (RuntimeException ignored) { } }
    }

    CheckoutView doCheckout(AuthUser u, UUID addressId, String key) {
        Cart cart = cart(u);
        CartView v = price(cart, true);
        if (v.lines().isEmpty()) throw ApiException.badRequest("CART_EMPTY", "Your cart is empty");
        List<String> issues = new ArrayList<>();
        for (LineView l : v.lines()) for (String p : l.problems()) if (!p.equals("PRICE_CHANGED")) issues.add(l.productTitle() + " (" + l.sku() + "): " + p.toLowerCase().replace('_', ' '));
        if (!issues.isEmpty()) throw ApiException.conflict("CART_HAS_ISSUES", "Fix these items first: " + String.join("; ", issues));
        if (v.lines().stream().anyMatch(l -> l.problems().contains("PRICE_CHANGED"))) throw ApiException.conflict("PRICE_CHANGED", "Some prices changed since you added them. Review your cart and try again.");
        Map<String, Object> address;
        try { address = customer.get("/api/internal/customer/" + u.userId() + "/addresses/" + addressId, Map.class); } catch (ApiException e) { throw ApiException.badRequest("ADDRESS_INVALID", "Choose one of your saved delivery addresses"); }
        checkouts.findByCartIdAndStatus(cart.getId(), "OPEN").ifPresent(old -> cancelSession(old, "Replaced by a new checkout"));
        String orderRef = "ORD-" + java.time.LocalDate.now().toString().replace("-", "") + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        // delivery: the pincode must be real and serviceable before any stock is held; the plan lists the nearest warehouses first
        String pincode = String.valueOf(address.get("postalCode"));
        List<Map<String, Object>> wanted = v.lines().stream().map(l -> Map.<String, Object>of("sku", l.sku(), "quantity", l.quantity())).toList();
        DeliveryCheck.Plan plan = delivery.plan(pincode, wanted);
        List<Map<String, Object>> reserve = v.lines().stream().map(l -> {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("sku", l.sku()); m.put("quantity", l.quantity());
            List<String> w = plan.preferredWarehouses().get(l.sku().toUpperCase()); if (w != null && !w.isEmpty()) m.put("warehouses", w);
            return m; }).toList();
        List<?> reserved;
        try { reserved = inventory.post("/api/internal/inventory/reserve", Map.of("orderRef", orderRef, "lines", reserve, "ttlMinutes", props.checkoutTtlMinutes()), List.class); }
        catch (ApiException e) {
            if ("INSUFFICIENT_STOCK".equals(e.code())) throw ApiException.conflict("INSUFFICIENT_STOCK", e.getMessage());
            // a timeout does not mean nothing was reserved: inventory may still commit this orderRef, so release it now
            // (the release is idempotent; inventory's expiry job remains the backstop if the reserve commits after this)
            release(orderRef); throw e;
        }
        // final estimate for the warehouses actually reserved (a concurrent checkout may have taken the nearest one), stored as the order's snapshot
        Object deliveryEstimate;
        try { deliveryEstimate = delivery.quote(orderRef, u.userId(), pincode, allocations(reserved, v.lines())); }
        catch (ApiException e) { release(orderRef); throw e; }
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("userId", u.userId()); snap.put("orderRef", orderRef); snap.put("couponCode", v.couponCode()); snap.put("address", address);
        if (deliveryEstimate != null) snap.put("delivery", deliveryEstimate);
        snap.put("lines", v.lines()); snap.put("subtotal", v.subtotal()); snap.put("promotionDiscount", v.promotionDiscount()); snap.put("couponDiscount", v.couponDiscount()); snap.put("shipping", v.shipping()); snap.put("total", v.total());
        Checkout k = new Checkout(); k.setId(UUID.randomUUID()); k.setCartId(cart.getId()); k.setUserId(u.userId()); k.setOrderRef(orderRef); k.setIdempotencyKey(key); k.setTotal(v.total());
        k.setExpiresAt(Instant.now().plus(props.checkoutTtlMinutes(), ChronoUnit.MINUTES));
        try { k.setSnapshot(json.writeValueAsString(snap)); checkouts.saveAndFlush(k); }
        catch (Exception e) { release(orderRef); if (e instanceof DataIntegrityViolationException) throw ApiException.conflict("CHECKOUT_IN_PROGRESS", "A checkout for this cart already exists"); throw new IllegalStateException(e); }
        return co(k);
    }

    /** sku + quantity + warehouse of each reservation (inventory-service reports the warehouse it reserved from). */
    static List<Map<String, Object>> allocations(List<?> reserved, List<LineView> lines) {
        Map<String, Integer> qty = new HashMap<>(); for (LineView l : lines) qty.merge(l.sku().toUpperCase(), l.quantity(), Integer::sum);
        List<Map<String, Object>> out = new ArrayList<>();
        if (reserved == null) return out;
        for (Object o : reserved) {
            if (!(o instanceof Map<?, ?> r) || r.get("sku") == null || r.get("warehouseCode") == null) return List.of();   // older inventory-service: no warehouse info
            String sku = String.valueOf(r.get("sku")).toUpperCase();
            out.add(Map.of("sku", sku, "quantity", r.get("quantity") instanceof Number n ? n.intValue() : qty.getOrDefault(sku, 1), "warehouseCode", String.valueOf(r.get("warehouseCode"))));
        }
        return out;
    }

    void release(String orderRef) { try { inventory.post("/api/internal/inventory/release", Map.of("orderRef", orderRef), Object.class); } catch (RuntimeException e) { log.error("Could not release stock for {}: {}", orderRef, e.getMessage()); } }

    @Transactional
    void cancelSession(Checkout k, String why) { k.setStatus("CANCELLED"); checkouts.saveAndFlush(k); release(k.getOrderRef()); log.info("Checkout {} cancelled: {}", k.getOrderRef(), why); }

    public CheckoutView getCheckout(AuthUser u, UUID id) { return co(checkouts.findByIdAndUserId(id, u.userId()).orElseThrow(() -> ApiException.notFound("CHECKOUT_NOT_FOUND", "Checkout not found"))); }

    @Transactional
    public CheckoutView cancelCheckout(AuthUser u, UUID id) {
        Checkout k = checkouts.findByIdAndUserId(id, u.userId()).orElseThrow(() -> ApiException.notFound("CHECKOUT_NOT_FOUND", "Checkout not found"));
        if (!"OPEN".equals(k.getStatus())) throw ApiException.conflict("NOT_OPEN", "This checkout is " + k.getStatus().toLowerCase());
        cancelSession(k, "Cancelled by customer"); return co(k);
    }

    // ---- internal (orders) ----
    public CheckoutView internalGet(UUID id) { return co(checkouts.findById(id).orElseThrow(() -> ApiException.notFound("CHECKOUT_NOT_FOUND", "Checkout not found"))); }

    @Transactional
    public CheckoutView internalComplete(UUID id) {
        Checkout k = checkouts.findById(id).orElseThrow(() -> ApiException.notFound("CHECKOUT_NOT_FOUND", "Checkout not found"));
        if ("COMPLETED".equals(k.getStatus())) return co(k);
        if (!"OPEN".equals(k.getStatus()) || k.getExpiresAt().isBefore(Instant.now())) throw ApiException.conflict("CHECKOUT_EXPIRED", "This checkout has expired; please start again");
        k.setStatus("COMPLETED"); checkouts.save(k);
        carts.findById(k.getCartId()).ifPresent(c -> { c.setStatus("CHECKED_OUT"); carts.save(c); });
        return co(k);
    }

    @Transactional
    public CheckoutView internalCancel(UUID id) { Checkout k = checkouts.findById(id).orElseThrow(() -> ApiException.notFound("CHECKOUT_NOT_FOUND", "Checkout not found")); if ("OPEN".equals(k.getStatus())) cancelSession(k, "Cancelled by order service"); return co(k); }

    @Scheduled(fixedDelay = 60_000)
    @Transactional
    public void housekeeping() {
        for (Checkout k : checkouts.findByStatusAndExpiresAtBefore("OPEN", Instant.now())) { k.setStatus("EXPIRED"); checkouts.save(k); release(k.getOrderRef()); }
        for (Cart c : carts.findByStatusAndExpiresAtBefore("ACTIVE", Instant.now())) { c.setStatus("EXPIRED"); carts.save(c); }
    }
}
