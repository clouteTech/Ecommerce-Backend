package com.shop.cart.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shop.common.client.InternalClient;
import com.shop.common.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Delivery checks at checkout, through shipping-service's internal API.
 * <ol>
 *   <li>{@link #plan}: before reserving - the pincode must be real and serviceable; returns, per SKU, the warehouses to reserve from (nearest first).</li>
 *   <li>{@link #quote}: after reserving - stores the final estimate for the warehouses actually reserved, as the order's snapshot.</li>
 * </ol>
 * A definite "no" (invalid or non-serviceable pincode) stops the checkout. If shipping-service cannot answer, checkout continues as before
 * this feature (no preference, no promised date) unless app.delivery-check.fail-closed=true.
 */
@Component
public class DeliveryCheck {
    private static final Logger log = LoggerFactory.getLogger(DeliveryCheck.class);
    public record Plan(Map<String, List<String>> preferredWarehouses) { static Plan none() { return new Plan(Map.of()); } }

    private final InternalClient shipping; private final boolean enabled, failClosed;

    public DeliveryCheck(@Qualifier("shippingClient") InternalClient shipping, @Value("${app.delivery-check.enabled:true}") boolean enabled, @Value("${app.delivery-check.fail-closed:false}") boolean failClosed) {
        this.shipping = shipping; this.enabled = enabled; this.failClosed = failClosed;
    }

    public Plan plan(String pincode, List<Map<String, Object>> lines) {
        if (!enabled) return Plan.none();
        JsonNode r;
        try { r = shipping.post("/api/internal/shipping/delivery-plan", Map.of("pincode", pincode, "items", lines), JsonNode.class); }
        catch (ApiException e) { return unavailable("plan", e); }
        JsonNode est = r.path("estimate");
        if (!est.path("serviceable").asBoolean(false))
            throw ApiException.conflict("DELIVERY_NOT_AVAILABLE", est.path("message").asText("We cannot deliver to pincode " + pincode));
        Map<String, List<String>> prefs = new HashMap<>();
        for (JsonNode p : r.withArray("plan")) { List<String> w = new ArrayList<>(); p.withArray("preferredWarehouses").forEach(x -> w.add(x.asText())); prefs.put(p.path("sku").asText().toUpperCase(), w); }
        return new Plan(prefs);
    }

    /** @return the stored estimate (to show on the payment page), or null when none was taken. Throws only when delivery became impossible. */
    public JsonNode quote(String orderRef, UUID userId, String pincode, List<Map<String, Object>> allocated) {
        if (!enabled || allocated.isEmpty()) return null;
        try {
            JsonNode q = shipping.post("/api/internal/shipping/delivery-quotes", Map.of("orderRef", orderRef, "userId", userId, "pincode", pincode, "items", allocated), JsonNode.class);
            return q.path("estimate");
        } catch (ApiException e) {
            if ("DELIVERY_NOT_AVAILABLE".equals(e.code())) throw e;
            unavailable("quote", e); return null;
        }
    }

    private Plan unavailable(String step, ApiException e) {
        if (failClosed) throw ApiException.conflict("DELIVERY_CHECK_UNAVAILABLE", "We could not confirm delivery to this address right now. Please try again shortly.");
        log.warn("checkout.delivery_check.skipped step={} reason={} {}", step, e.code(), e.getMessage());
        return Plan.none();
    }
}
