package com.shop.shipping.delivery.geo;

import com.fasterxml.jackson.databind.JsonNode;
import com.shop.shipping.delivery.config.DeliveryProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Optional;

/**
 * OpenStreetMap Nominatim postal-code search (structured query: postalcode + countrycodes=in). Honours the public usage policy:
 * a single request at a time no faster than {@code minIntervalMs}, an identifying User-Agent, and every answer cached by the caller.
 * Only the pincode is sent; no customer data leaves the service.
 */
@Component
@ConditionalOnProperty(prefix = "app.delivery.geocoding", name = "provider", havingValue = "nominatim", matchIfMissing = true)
public class NominatimGeocodingProvider implements GeocodingProvider {
    private static final Logger log = LoggerFactory.getLogger(NominatimGeocodingProvider.class);

    private final RestClient http; private final DeliveryProperties.Geocoding cfg;
    private long nextSlotAt = 0L;   // guarded by this

    @Autowired
    public NominatimGeocodingProvider(DeliveryProperties props) { this(props, buildClient(props.geocoding())); }

    NominatimGeocodingProvider(DeliveryProperties props, RestClient http) { this.cfg = props.geocoding(); this.http = http; }

    static RestClient buildClient(DeliveryProperties.Geocoding g) {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory(); f.setConnectTimeout(g.timeoutMs()); f.setReadTimeout(g.timeoutMs());
        return RestClient.builder().baseUrl(g.baseUrl()).requestFactory(f).defaultHeader("User-Agent", g.userAgent()).defaultHeader("Accept", "application/json").build();
    }

    @Override public String sourceName() { return "OSM_NOMINATIM"; }

    @Override
    public Optional<PincodeLocation> lookup(String pincode) {
        waitForSlot();
        long t0 = System.nanoTime();
        JsonNode body;
        try {
            body = http.get().uri(u -> u.path("/search").queryParam("postalcode", pincode).queryParam("countrycodes", "in").queryParam("format", "jsonv2")
                    .queryParam("addressdetails", 1).queryParam("limit", 3).build()).retrieve().body(JsonNode.class);
        } catch (RuntimeException e) {
            log.warn("geocoding.failed provider=nominatim pincode={} error={}", pincode, e.getMessage());
            throw new GeocodingUnavailableException("Pincode lookup service is unavailable", e);
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Optional<PincodeLocation> found = parse(pincode, body);
        log.info("geocoding.lookup provider=nominatim pincode={} found={} ms={}", pincode, found.isPresent(), ms);
        return found;
    }

    /** Accepts only a result that is in India, is for exactly this postcode, and lies inside India's bounding box. */
    static Optional<PincodeLocation> parse(String pincode, JsonNode body) {
        if (body == null || !body.isArray()) throw new GeocodingUnavailableException("Unexpected response from the pincode lookup service");
        for (JsonNode r : body) {
            JsonNode a = r.path("address");
            String postcode = a.path("postcode").asText(r.path("name").asText(""));
            if (!pincode.equals(postcode.replace(" ", "")) || !"in".equalsIgnoreCase(a.path("country_code").asText("in"))) continue;
            double lat, lon;
            try { lat = Double.parseDouble(r.path("lat").asText()); lon = Double.parseDouble(r.path("lon").asText()); } catch (NumberFormatException e) { continue; }
            GeoPoint p = new GeoPoint(lat, lon);
            if (!p.withinIndia()) continue;
            String place = first(a, "suburb", "neighbourhood", "village", "town", "city");
            String district = first(a, "state_district", "county", "city");
            return Optional.of(new PincodeLocation(pincode, p, place, district, blankToNull(a.path("state").asText(""))));
        }
        return Optional.empty();
    }

    private void waitForSlot() {
        long wait;
        synchronized (this) {
            long now = System.currentTimeMillis(), slot = Math.max(now, nextSlotAt);
            wait = slot - now;
            if (wait > cfg.maxWaitMs()) throw new GeocodingUnavailableException("Pincode lookup is busy; please try again in a moment");
            nextSlotAt = slot + cfg.minIntervalMs();
        }
        if (wait > 0) try { Thread.sleep(wait); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new GeocodingUnavailableException("Interrupted", e); }
    }

    private static String first(JsonNode a, String... keys) { for (String k : keys) { String v = a.path(k).asText(""); if (!v.isBlank()) return v; } return null; }
    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s; }
}
