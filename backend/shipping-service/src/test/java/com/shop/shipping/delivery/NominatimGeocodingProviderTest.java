package com.shop.shipping.delivery;

import com.shop.shipping.delivery.config.DeliveryProperties;
import com.shop.shipping.delivery.geo.GeocodingProvider.GeocodingUnavailableException;
import com.shop.shipping.delivery.geo.GeocodingProvider.PincodeLocation;
import com.shop.shipping.delivery.geo.NominatimGeocodingProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the real HTTP adapter against a local stub that returns a response captured from Nominatim on 2026-12-17. */
class NominatimGeocodingProviderTest {
    static final String BENGALURU = """
            [{"lat":"12.9797037","lon":"77.5946950","name":"560001","address":{"postcode":"560001","suburb":"Sampangirama Nagar","city":"Bengaluru",
              "state_district":"Bengaluru Urban","state":"Karnataka","country":"India","country_code":"in"}}]""";

    record Stub(HttpServer server, AtomicInteger calls) implements AutoCloseable { public void close() { server.stop(0); } String url() { return "http://localhost:" + server.getAddress().getPort(); } }

    static Stub stub(int status, String body) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress(0), 0); AtomicInteger calls = new AtomicInteger();
        s.createContext("/search", ex -> { calls.incrementAndGet(); byte[] b = body.getBytes(StandardCharsets.UTF_8); ex.getResponseHeaders().add("Content-Type", "application/json"); ex.sendResponseHeaders(status, b.length); ex.getResponseBody().write(b); ex.close(); });
        s.start(); return new Stub(s, calls);
    }

    static NominatimGeocodingProvider provider(String url, long minInterval, long maxWait) {
        return new NominatimGeocodingProvider(new DeliveryProperties("Asia/Kolkata", LocalTime.NOON, true, 24, "haversine", new DeliveryProperties.Geocoding("nominatim", url, "test-agent/1.0", minInterval, maxWait, 2000, 7)));
    }

    /** Regression: Spring must be able to pick the production constructor (the context failed to start without @Autowired). */
    @Test void springCanCreateTheProvider() {
        try (var ctx = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            ctx.registerBean(DeliveryProperties.class, () -> new DeliveryProperties("Asia/Kolkata", LocalTime.NOON, true, 24, "haversine", new DeliveryProperties.Geocoding("nominatim", "http://localhost:1", "test-agent/1.0", 0, 0, 2000, 7)));
            ctx.register(NominatimGeocodingProvider.class);
            ctx.refresh();
            assertNotNull(ctx.getBean(NominatimGeocodingProvider.class));
        }
    }

    @Test void parsesARealResponse() throws Exception {
        try (Stub s = stub(200, BENGALURU)) {
            Optional<PincodeLocation> r = provider(s.url(), 0, 1000).lookup("560001");
            assertTrue(r.isPresent());
            assertEquals(12.9797037, r.get().point().latitude(), 1e-9); assertEquals("Karnataka", r.get().state()); assertEquals("Bengaluru Urban", r.get().district());
        }
    }

    @Test void emptyResultMeansNoSuchPincode() throws Exception {
        try (Stub s = stub(200, "[]")) { assertTrue(provider(s.url(), 0, 1000).lookup("999999").isEmpty()); }
    }

    @Test void resultsForAnotherPostcodeOrOutsideIndiaAreIgnored() throws Exception {
        String other = BENGALURU.replace("\"560001\"", "\"560002\"");
        String abroad = BENGALURU.replace("12.9797037", "51.5").replace("77.5946950", "-0.12");
        try (Stub a = stub(200, other); Stub b = stub(200, abroad)) {
            assertTrue(provider(a.url(), 0, 1000).lookup("560001").isEmpty());
            assertTrue(provider(b.url(), 0, 1000).lookup("560001").isEmpty());
        }
    }

    @Test void serverErrorsAndTimeoutsAreUnavailableNotNotFound() throws Exception {
        try (Stub s = stub(503, "{}")) { assertThrows(GeocodingUnavailableException.class, () -> provider(s.url(), 0, 1000).lookup("560001")); }
        assertThrows(GeocodingUnavailableException.class, () -> provider("http://localhost:1", 0, 1000).lookup("560001"));   // nothing listens on port 1
    }

    @Test void respectsTheRateLimitAndRefusesToQueueTooLong() throws Exception {
        try (Stub s = stub(200, BENGALURU)) {
            NominatimGeocodingProvider p = provider(s.url(), 400, 500);
            long t0 = System.nanoTime();
            p.lookup("560001"); p.lookup("560001");
            assertTrue((System.nanoTime() - t0) / 1_000_000 >= 390, "second call waits for its slot");
            NominatimGeocodingProvider busy = provider(s.url(), 5_000, 100);
            busy.lookup("560001");
            assertThrows(GeocodingUnavailableException.class, () -> busy.lookup("560001"));
            assertEquals(3, s.calls().get());
        }
    }
}
