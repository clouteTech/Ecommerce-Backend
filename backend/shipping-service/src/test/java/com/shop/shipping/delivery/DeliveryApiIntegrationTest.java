package com.shop.shipping.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.JwtService;
import com.shop.shipping.delivery.service.DeliveryEventConsumer;
import com.shop.shipping.delivery.service.InventoryGateway;
import com.shop.shipping.delivery.service.InventoryGateway.StockOption;
import com.shop.shipping.delivery.service.InventoryGateway.Warehouse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.*;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * API integration test on the real application context: PostgreSQL (Testcontainers) migrated by Flyway V1..V3 with the shipped seed data,
 * the real security filter chain and JWTs, controllers, services and repositories. Only the neighbouring services are stubbed
 * (inventory stock, order lookup), and the geocoder is off (directory only) so no external call is made.
 */
@Testcontainers
@SpringBootTest(properties = {
        "JWT_SECRET=integration-test-secret-integration-test-secret-0123456789", "INTERNAL_API_KEY=integration-internal-key-0123", "POSTGRES_PASSWORD=unused",
        "app.delivery.geocoding.provider=none", "KAFKA_BOOTSTRAP="})
@AutoConfigureMockMvc
class DeliveryApiIntegrationTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    @DynamicPropertySource static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl); r.add("spring.datasource.username", PG::getUsername); r.add("spring.datasource.password", PG::getPassword);
    }

    /** Thursday 17 Dec 2026, 10:00 IST. */
    @TestConfiguration static class FixedClock { @Bean @Primary Clock testClock() { return Clock.fixed(Instant.parse("2026-12-17T04:30:00Z"), ZoneOffset.UTC); } }

    static final String KEY = "integration-internal-key-0123";
    static final Warehouse CHENNAI = new Warehouse("WH-CHN-01", "Chennai FC", "Chennai", "Tamil Nadu", "600001", null, null, 1, LocalTime.of(14, 0), "ACTIVE", true);
    static final Warehouse MUMBAI = new Warehouse("WH-MUM-01", "Mumbai FC", "Mumbai", "Maharashtra", "400001", null, null, 1, LocalTime.of(14, 0), "ACTIVE", true);

    @Autowired MockMvc mvc; @Autowired ObjectMapper json; @Autowired JdbcTemplate jdbc; @Autowired JwtService jwt; @Autowired DeliveryEventConsumer consumer;
    @MockitoBean InventoryGateway inventory;
    @MockitoBean(name = "orderClient") InternalClient orders;

    @BeforeEach void stock() {
        when(inventory.forSkus(anyList())).thenReturn(List.of(new StockOption("AERO-15-I5", "p2", "s1", "WH-CHN-01", 12, CHENNAI), new StockOption("AERO-15-I7", "p2", "s1", "WH-MUM-01", 3, MUMBAI)));
        when(inventory.forProduct("p2")).thenReturn(List.of(new StockOption("AERO-15-I5", "p2", "s1", "WH-CHN-01", 12, CHENNAI), new StockOption("AERO-15-I7", "p2", "s1", "WH-MUM-01", 3, MUMBAI)));
    }

    @Test void migrationsCreateTablesAndSeedData() {
        assertEquals(5, jdbc.queryForObject("select count(*) from delivery_estimation_rules where active", Integer.class));
        assertEquals(10, jdbc.queryForObject("select count(*) from pincode_directory where lookup_status = 'FOUND'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from pincode_serviceability where length(pincode_prefix) not in (3, 6)", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from information_schema.columns where table_name = 'shipments' and column_name in ('delivery_estimate_id', 'estimated_delivery_start')", Integer.class));
    }

    @Test void serviceabilityDistinguishesTheThreeOutcomesWithoutSignIn() throws Exception {
        postJson("/api/shipping/serviceability", "{\"pincode\":\"560001\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SERVICEABLE")).andExpect(jsonPath("$.destination.state").value("Karnataka"));
        postJson("/api/shipping/serviceability", "{\"pincode\":\"999999\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INVALID_PINCODE")).andExpect(jsonPath("$.valid").value(false));
        jdbc.update("update pincode_serviceability set serviceable = false where pincode_prefix = '122'");
        try {
            postJson("/api/shipping/serviceability", "{\"pincode\":\"122001\"}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("NOT_SERVICEABLE")).andExpect(jsonPath("$.valid").value(true));
        } finally { jdbc.update("update pincode_serviceability set serviceable = true where pincode_prefix = '122'"); }
    }

    @Test void malformedPincodeIs400() throws Exception {
        postJson("/api/shipping/serviceability", "{\"pincode\":\"5600\"}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.pincode").exists());
        postJson("/api/shipping/estimate", "{\"pincode\":\"560001\",\"items\":[]}").andExpect(status().isBadRequest());
    }

    @Test void estimateReturnsRealDistanceDatesAndSplitShipment() throws Exception {
        postJson("/api/shipping/estimate", "{\"pincode\":\"560001\",\"items\":[{\"sku\":\"AERO-15-I5\",\"quantity\":1},{\"sku\":\"AERO-15-I7\",\"quantity\":1}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceable").value(true)).andExpect(jsonPath("$.deliverable").value(true)).andExpect(jsonPath("$.splitShipment").value(true))
                .andExpect(jsonPath("$.deliveryEstimates[0].warehouseCode").value("WH-CHN-01")).andExpect(jsonPath("$.deliveryEstimates[0].distanceKm").value(290.3))
                .andExpect(jsonPath("$.deliveryEstimates[0].minDeliveryDays").value(3)).andExpect(jsonPath("$.deliveryEstimates[0].maxDeliveryDays").value(5))
                .andExpect(jsonPath("$.deliveryEstimates[0].estimatedDeliveryStart").value("2026-12-22")).andExpect(jsonPath("$.deliveryEstimates[0].estimatedDeliveryEnd").value("2026-12-24"))
                .andExpect(jsonPath("$.deliveryEstimates[1].distanceKm").value(838.8))
                .andExpect(jsonPath("$.deliveryEstimates[1].estimatedDeliveryEnd").value("2026-12-28"))   // seeded Christmas holiday and Sunday skipped
                .andExpect(jsonPath("$.estimatedDeliveryEnd").value("2026-12-28")).andExpect(jsonPath("$.shipments", hasSize(2)));
    }

    @Test void productPageEstimateForOneVariant() throws Exception {
        postJson("/api/shipping/products/p2/delivery-estimate", "{\"pincode\":\"560001\",\"sku\":\"AERO-15-I5\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryEstimates", hasSize(1))).andExpect(jsonPath("$.deliveryEstimates[0].warehouseCity").value("Chennai"))
                .andExpect(jsonPath("$.deliveryEstimates[0].warehouseCode").value("WH-CHN-01"));
    }

    @Test void orderEndpointsNeedSignIn() throws Exception {
        mvc.perform(get("/api/shipping/orders/" + UUID.randomUUID() + "/delivery-details")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/internal/shipping/delivery-quotes").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
    }

    @Test void checkoutSnapshotIsConfirmedByOrderCreatedAndShownToTheOwner() throws Exception {
        UUID user = UUID.randomUUID(), orderId = UUID.randomUUID(); String ref = "ORD-IT-" + UUID.randomUUID().toString().substring(0, 6);
        String quote = "{\"orderRef\":\"" + ref + "\",\"userId\":\"" + user + "\",\"pincode\":\"560001\",\"items\":[{\"sku\":\"AERO-15-I7\",\"quantity\":1,\"warehouseCode\":\"WH-MUM-01\"}]}";
        mvc.perform(post("/api/internal/shipping/delivery-quotes").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(quote))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(true)).andExpect(jsonPath("$.status").value("QUOTED"));
        // repeated call (checkout retry) is idempotent
        mvc.perform(post("/api/internal/shipping/delivery-quotes").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(quote)).andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("select count(*) from delivery_estimates where order_ref = ?", Integer.class, ref));

        ObjectNode data = json.createObjectNode().put("orderId", orderId.toString()).put("orderNumber", ref);
        consumer.handle(new EventEnvelope(UUID.randomUUID(), "OrderCreated", 1, Instant.now(), "order-service", orderId.toString(), data));
        assertEquals("CONFIRMED", jdbc.queryForObject("select status from delivery_estimates where order_ref = ?", String.class, ref));

        ObjectNode view = json.createObjectNode(); view.putObject("order").put("userId", user.toString()).put("orderNumber", ref); view.putObject("address").put("postalCode", "560001"); view.putArray("items");
        when(orders.get(eq("/api/internal/orders/" + orderId), any())).thenReturn(view);
        mvc.perform(get("/api/shipping/orders/" + orderId + "/delivery-details").header("Authorization", "Bearer " + jwt.issue(user, "CUSTOMER", List.of("CUSTOMER"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orderNumber").value(ref)).andExpect(jsonPath("$.deliveryPincode").value("560001"))
                .andExpect(jsonPath("$.estimateStatus").value("CONFIRMED")).andExpect(jsonPath("$.estimatedDeliveryEnd").value("2026-12-28"))
                .andExpect(jsonPath("$.promised.deliveryEstimates[0].warehouseCode").value("WH-MUM-01"));
        // another customer gets 404, not someone else's data
        mvc.perform(get("/api/shipping/orders/" + orderId + "/delivery-details").header("Authorization", "Bearer " + jwt.issue(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"))))
                .andExpect(status().isNotFound());
        // a later rule change does not move the promised date
        jdbc.update("update delivery_estimation_rules set min_days = 9, max_days = 12 where shipping_method = 'STANDARD' and min_km = 500");
        try {
            mvc.perform(get("/api/shipping/orders/" + orderId + "/delivery-details").header("Authorization", "Bearer " + jwt.issue(user, "CUSTOMER", List.of("CUSTOMER"))))
                    .andExpect(jsonPath("$.estimatedDeliveryEnd").value("2026-12-28"));
        } finally { jdbc.update("update delivery_estimation_rules set min_days = 5, max_days = 7 where shipping_method = 'STANDARD' and min_km = 500"); }
    }

    @Test void internalPincodeLookupForWarehouseVerification() throws Exception {
        mvc.perform(get("/api/internal/shipping/pincodes/400001").header("X-Internal-Key", KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FOUND")).andExpect(jsonPath("$.state").value("Maharashtra"))
                .andExpect(jsonPath("$.district").value("Mumbai City District"))
                .andExpect(jsonPath("$.latitude").value(18.99381)).andExpect(jsonPath("$.longitude").value(72.854669))
                .andExpect(jsonPath("$.source").value("OSM_NOMINATIM"));
        mvc.perform(get("/api/internal/shipping/pincodes/999999").header("X-Internal-Key", KEY)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NOT_FOUND"));
        mvc.perform(get("/api/internal/shipping/pincodes/012345").header("X-Internal-Key", KEY)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INVALID_FORMAT"));
        mvc.perform(get("/api/internal/shipping/pincodes/400001")).andExpect(status().isUnauthorized());   // internal key required
    }

    @Test void databaseRejectsInvalidConfiguration() {
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> jdbc.update("insert into delivery_holiday_calendar (holiday_date, name) values ('2026-12-25', 'Duplicate')"));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> jdbc.update("insert into delivery_estimation_rules (shipping_method, min_km, max_km, min_days, max_days) values ('STANDARD', 5000, 6000, 4, 2)"));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> jdbc.update("insert into pincode_serviceability (pincode_prefix) values ('0560')"));
    }

    private org.springframework.test.web.servlet.ResultActions postJson(String url, String body) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

}
