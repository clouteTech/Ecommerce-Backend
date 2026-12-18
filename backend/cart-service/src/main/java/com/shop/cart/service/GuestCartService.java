package com.shop.cart.service;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;

/**
 * Cart of a signed-out visitor, kept in Redis under the guest session ("guestcart:{sessionKey}", a hash of sku -> quantity).
 * The session itself is owned by guest-service ("guest:{sessionKey}"); a missing session means it expired, and so has the cart.
 * Nothing is reserved and no coupon applies until the visitor signs in and the cart is claimed.
 */
@Service
public class GuestCartService {
    private static final Duration TTL = Duration.ofDays(7);
    private final StringRedisTemplate redis; private final CartService carts; private final com.shop.cart.config.AppProps props;

    public GuestCartService(StringRedisTemplate redis, CartService carts, com.shop.cart.config.AppProps props) { this.redis = redis; this.carts = carts; this.props = props; }

    public record GuestLine(String sku, String productId, String productTitle, String imageId, Map<String, String> attributes, int quantity, BigDecimal unitPrice, BigDecimal lineTotal, int available, boolean purchasable) {}
    public record GuestCart(List<GuestLine> lines, int itemCount, BigDecimal subtotal, String note) {}

    private String key(String session) { return "guestcart:" + session; }

    /** The session must exist (created through guest-service); an unknown or expired one is refused. */
    private void requireSession(String session) {
        if (session == null || !session.matches("^[A-Za-z0-9_-]{16,64}$")) throw ApiException.badRequest("GUEST_SESSION_REQUIRED", "A guest session is required");
        Boolean alive; try { alive = redis.hasKey("guest:" + session); } catch (RuntimeException e) { throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "GUEST_CART_UNAVAILABLE", "The guest cart is temporarily unavailable"); }
        if (!Boolean.TRUE.equals(alive)) { redis.delete(key(session)); throw new ApiException(org.springframework.http.HttpStatus.GONE, "GUEST_SESSION_EXPIRED", "Your browsing session expired. Start again; your cart is empty."); }
    }

    private Map<String, Integer> read(String session) {
        Map<Object, Object> raw = redis.opsForHash().entries(key(session)); Map<String, Integer> m = new LinkedHashMap<>();
        raw.forEach((k, v) -> { try { m.put(k.toString(), Integer.parseInt(v.toString())); } catch (NumberFormatException ignored) { } }); return m;
    }

    public GuestCart view(String session) {
        requireSession(session); Map<String, Integer> raw = read(session);
        if (raw.isEmpty()) return new GuestCart(List.of(), 0, BigDecimal.ZERO.setScale(2), "Sign in to apply coupons and check out.");
        Map<String, CartService.SkuInfo> info = carts.skuInfo(raw.keySet()); Map<String, CartService.Avail> av = carts.availability(raw.keySet());
        List<GuestLine> lines = new ArrayList<>(); BigDecimal sub = BigDecimal.ZERO; int count = 0;
        for (var e : raw.entrySet()) {
            CartService.SkuInfo s = info.get(e.getKey()); CartService.Avail a = av.get(e.getKey()); int q = e.getValue();
            boolean ok = s != null && "PUBLISHED".equals(s.productStatus()) && "ACTIVE".equals(s.variantStatus()) && s.price() != null;
            if (!ok) { redis.opsForHash().delete(key(session), e.getKey()); continue; }   // delisted since it was added
            BigDecimal total = CartService.money(s.price().multiply(BigDecimal.valueOf(q))); int avail = a == null ? 0 : a.available();
            lines.add(new GuestLine(s.sku(), s.productId(), s.productTitle(), s.primaryImageId(), s.attributes(), q, s.price(), total, avail, avail >= q));
            sub = sub.add(total); count += q;
        }
        return new GuestCart(lines, count, CartService.money(sub), "Offers and coupons are applied when you sign in. Stock is held only at checkout.");
    }

    public GuestCart add(String session, String skuIn, int qty) {
        requireSession(session); String sku = skuIn.trim().toUpperCase();
        CartService.SkuInfo s = carts.skuInfo(List.of(sku)).get(sku);
        if (s == null || !"PUBLISHED".equals(s.productStatus()) || !"ACTIVE".equals(s.variantStatus()) || s.price() == null) throw ApiException.notFound("SKU_UNAVAILABLE", "This product is not available");
        int max = props.maxQtyPerSku(); int target = read(session).getOrDefault(sku, 0) + qty;
        if (target > max) throw ApiException.badRequest("QUANTITY_LIMIT", "You can buy at most " + max + " of one item");
        CartService.Avail a = carts.availability(List.of(sku)).get(sku);
        if (a == null || !a.inStock()) throw ApiException.conflict("OUT_OF_STOCK", "This item is out of stock");
        if (a.available() < target) throw ApiException.conflict("INSUFFICIENT_STOCK", "Only " + a.available() + " left in stock");
        if (read(session).size() >= 50 && !read(session).containsKey(sku)) throw ApiException.badRequest("CART_FULL", "The cart holds at most 50 different items");
        redis.opsForHash().put(key(session), sku, String.valueOf(target)); redis.expire(key(session), TTL);
        return view(session);
    }

    public GuestCart setQuantity(String session, String skuIn, int qty) {
        requireSession(session); String sku = skuIn.trim().toUpperCase();
        if (!read(session).containsKey(sku)) throw ApiException.notFound("ITEM_NOT_FOUND", "Cart item not found");
        if (qty > props.maxQtyPerSku()) throw ApiException.badRequest("QUANTITY_LIMIT", "You can buy at most " + props.maxQtyPerSku() + " of one item");
        CartService.Avail a = carts.availability(List.of(sku)).get(sku);
        if (a == null || a.available() < qty) throw ApiException.conflict("INSUFFICIENT_STOCK", "Only " + (a == null ? 0 : a.available()) + " left in stock");
        redis.opsForHash().put(key(session), sku, String.valueOf(qty)); redis.expire(key(session), TTL); return view(session);
    }

    public GuestCart remove(String session, String skuIn) { requireSession(session); redis.opsForHash().delete(key(session), skuIn.trim().toUpperCase()); return view(session); }

    /**
     * After sign-in: move the visitor's cart into the customer's own cart (quantities add up, unavailable items are skipped) and
     * delete the guest cart. Claiming twice, or with a missing/expired session, is harmless and simply returns the customer's cart.
     */
    public CartService.CartView claim(AuthUser u, String session) {
        if (session == null || !session.matches("^[A-Za-z0-9_-]{16,64}$")) return carts.view(u);
        Map<String, Integer> raw; try { raw = read(session); } catch (RuntimeException e) { return carts.view(u); }
        if (raw.isEmpty()) return carts.view(u);
        CartService.CartView v = carts.merge(u, new ArrayList<>(raw.entrySet())); redis.delete(key(session)); return v;
    }
}
