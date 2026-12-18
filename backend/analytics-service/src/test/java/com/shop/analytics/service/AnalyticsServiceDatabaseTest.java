package com.shop.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Real PostgreSQL (Testcontainers) with the real Flyway migration. Downstream services are mocked, so nothing outside the container is touched.
 * Every test uses its own calendar month so the shared database never mixes figures between tests.
 */
@Testcontainers
class AnalyticsServiceDatabaseTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static final ObjectMapper JSON = new ObjectMapper();
    static JdbcTemplate jdbc;

    InternalClient authz = mock(InternalClient.class), orders = mock(InternalClient.class), seller = mock(InternalClient.class);
    AnalyticsService svc;
    final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
    }

    @BeforeEach
    void allowReports() {
        svc = new AnalyticsService(jdbc, authz, orders, seller, JSON, "");
        when(authz.post(anyString(), any(), eq(AnalyticsService.Decision.class))).thenReturn(new AnalyticsService.Decision(true, "ok", "p"));
    }

    private EventEnvelope event(String type, String source, String occurredAt, String data) throws Exception {
        return new EventEnvelope(UUID.randomUUID(), type, 1, Instant.parse(occurredAt), source, UUID.randomUUID().toString(), JSON.readTree(data));
    }

    private ApiException denied(Runnable r) {
        return assertThrows(ApiException.class, r::run);
    }

    // ---- schema ----

    @Test
    void migrationCreatesTheReadModelTables() {
        for (String t : List.of("daily_platform_metrics", "customer_daily_activity", "order_item_facts", "analytics_cursors", "processed_events", "outbox_events"))
            assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.tables where table_name = ?", Integer.class, t), t);
    }

    // ---- event handling ----

    @Test
    void paidOrderAddsRevenueWithExactDecimalsAndRecordsTheCustomer() throws Exception {
        UUID buyer = UUID.randomUUID();
        svc.handle(event("OrderPaid", "payment-service", "2025-01-10T06:00:00Z", "{\"total\":\"1200.55\",\"userId\":\"" + buyer + "\"}"));
        svc.handle(event("OrderPaid", "payment-service", "2025-01-10T07:00:00Z", "{\"total\":\"0.10\",\"userId\":\"" + buyer + "\"}"));
        Map<String, Object> day = jdbc.queryForMap("select orders_paid, revenue from daily_platform_metrics where metric_date = date '2025-01-10'");
        assertEquals(2, day.get("orders_paid"));
        assertEquals(new BigDecimal("1200.65"), day.get("revenue"));
        Map<String, Object> c = jdbc.queryForMap("select orders, spend from customer_daily_activity where user_id = ?", buyer);
        assertEquals(2, c.get("orders"));
        assertEquals(new BigDecimal("1200.65"), c.get("spend"));
    }

    @Test
    void theSameEventIsAppliedOnlyOnce() throws Exception {
        EventEnvelope e = event("OrderCreated", "order-service", "2025-02-03T06:00:00Z", "{}");
        svc.handle(e);
        svc.handle(e);
        svc.handle(e);
        assertEquals(1, jdbc.queryForObject("select orders_placed from daily_platform_metrics where metric_date = date '2025-02-03'", Integer.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from processed_events where event_id = ?", Integer.class, e.eventId()));
    }

    @Test
    void indianCalendarDayIsUsedNotUtc() throws Exception {
        // 20:00 UTC on 4 March is 01:30 IST on 5 March
        svc.handle(event("OrderCreated", "order-service", "2025-03-04T20:00:00Z", "{}"));
        assertEquals(1, jdbc.queryForObject("select count(*) from daily_platform_metrics where metric_date = date '2025-03-05' and orders_placed = 1", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from daily_platform_metrics where metric_date = date '2025-03-04'", Integer.class));
    }

    @Test
    void refundIsCountedOnlyWhenThePaymentServiceAnnouncesIt() throws Exception {
        svc.handle(event("RefundCompleted", "returns-service", "2025-04-02T06:00:00Z", "{\"amount\":\"500.00\"}"));
        assertEquals(0, jdbc.queryForObject("select count(*) from daily_platform_metrics where metric_date = date '2025-04-02'", Integer.class), "the returns service copy is ignored");
        svc.handle(event("RefundCompleted", "payment-service", "2025-04-02T06:00:00Z", "{\"amount\":\"500.00\"}"));
        assertEquals(new BigDecimal("500.00"), jdbc.queryForObject("select refunds from daily_platform_metrics where metric_date = date '2025-04-02'", BigDecimal.class));
    }

    @Test
    void cashOnDeliveryRevenueIsCountedAtDeliveryButOnlineOrdersAreNot() throws Exception {
        svc.handle(event("OrderDelivered", "order-service", "2025-05-06T06:00:00Z", "{\"paymentMethod\":\"COD\",\"total\":\"300.00\"}"));
        svc.handle(event("OrderDelivered", "order-service", "2025-05-06T08:00:00Z", "{\"paymentMethod\":\"ONLINE\",\"total\":\"900.00\"}"));
        Map<String, Object> d = jdbc.queryForMap("select orders_delivered, revenue from daily_platform_metrics where metric_date = date '2025-05-06'");
        assertEquals(2, d.get("orders_delivered"));
        assertEquals(new BigDecimal("300.00"), d.get("revenue"));
    }

    @Test
    void otherCountersAreBumped() throws Exception {
        svc.handle(event("OrderCancelled", "order-service", "2025-06-01T06:00:00Z", "{}"));
        svc.handle(event("ReturnRequested", "returns-service", "2025-06-01T06:00:00Z", "{}"));
        svc.handle(event("SupportTicketCreated", "support-service", "2025-06-01T06:00:00Z", "{}"));
        svc.handle(event("LoyaltyPointsEarned", "loyalty-service", "2025-06-01T06:00:00Z", "{\"points\":48}"));
        Map<String, Object> d = jdbc.queryForMap("select orders_cancelled, returns_requested, tickets_opened, loyalty_points_earned from daily_platform_metrics where metric_date = date '2025-06-01'");
        assertEquals(1, d.get("orders_cancelled"));
        assertEquals(1, d.get("returns_requested"));
        assertEquals(1, d.get("tickets_opened"));
        assertEquals(48, d.get("loyalty_points_earned"));
    }

    @Test
    void unknownEventTypesAreIgnoredAndNotMarkedProcessed() throws Exception {
        EventEnvelope e = event("SomethingNew", "x", "2025-07-01T06:00:00Z", "{}");
        svc.handle(e);
        assertEquals(0, jdbc.queryForObject("select count(*) from processed_events where event_id = ?", Integer.class, e.eventId()));
    }

    @Test
    void failedHandlingIsRolledBackSoTheConsumerCanRetry() throws Exception {
        EventEnvelope bad = event("OrderPaid", "payment-service", "2025-08-01T06:00:00Z", "{\"total\":\"not-a-number\"}");
        assertThrows(RuntimeException.class, () -> svc.handle(bad));
        assertEquals(0, jdbc.queryForObject("select count(*) from processed_events where event_id = ?", Integer.class, bad.eventId()), "not remembered, so a retry is possible");
    }

    // ---- permission ----

    @Test
    void everyReadRequiresTheViewReportsPermission() {
        when(authz.post(anyString(), any(), eq(AnalyticsService.Decision.class))).thenReturn(new AnalyticsService.Decision(false, "no", "p"));
        for (Runnable call : List.<Runnable>of(() -> svc.overview(admin, null, null), () -> svc.daily(admin, null, null), () -> svc.products(admin, null, null, 5),
                () -> svc.sellers(admin, null, null), () -> svc.customers(admin, null, null, 5), () -> svc.dailyCsv(admin, null, null))) {
            ApiException e = denied(call);
            assertEquals(HttpStatus.FORBIDDEN, e.status());
            assertEquals("PERMISSION_DENIED", e.code());
        }
    }

    @Test
    void missingAuthorizationAnswerFailsClosed() {
        when(authz.post(anyString(), any(), eq(AnalyticsService.Decision.class))).thenReturn(null);
        assertEquals("PERMISSION_DENIED", denied(() -> svc.overview(admin, null, null)).code());
    }

    @Test
    void anUnavailableAuthorizationServiceFailsClosedWith503() {
        when(authz.post(anyString(), any(), eq(AnalyticsService.Decision.class)))
                .thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "Authorization service is unavailable"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, denied(() -> svc.daily(admin, null, null)).status());
    }

    // ---- date range validation (boundaries) ----

    @Test
    void invalidDatesAreRejectedWithAClearCode() {
        assertEquals("DATE_INVALID", denied(() -> svc.overview(admin, "31-12-2025", "2025-12-31")).code());
        assertEquals("DATE_INVALID", denied(() -> svc.overview(admin, "2025-02-30", null)).code());
        assertEquals("DATE_INVALID", denied(() -> svc.daily(admin, "yesterday", null)).code());
    }

    @Test
    void startAfterEndIsRejected() {
        assertEquals("RANGE_INVALID", denied(() -> svc.overview(admin, "2025-09-10", "2025-09-09")).code());
    }

    @Test
    void rangeBoundaryIs365DaysBetweenStartAndEnd() {
        assertDoesNotThrow(() -> svc.overview(admin, "2024-01-01", "2024-12-31"), "366 days inclusive (2024 is a leap year) is the maximum");
        assertEquals("RANGE_TOO_LONG", denied(() -> svc.overview(admin, "2024-01-01", "2025-01-01")).code());
        assertDoesNotThrow(() -> svc.overview(admin, "2025-09-10", "2025-09-10"), "a single day is valid");
    }

    @Test
    void blankDatesFallBackToTheLast30Days() {
        List<Map<String, Object>> days = svc.daily(admin, "", " ");
        assertEquals(30, days.size());
    }

    // ---- reads ----

    @Test
    void dailySeriesIsZeroFilledForDaysWithoutEvents() throws Exception {
        svc.handle(event("OrderCreated", "order-service", "2024-02-05T06:00:00Z", "{}"));
        List<Map<String, Object>> days = svc.daily(admin, "2024-02-01", "2024-02-10");
        assertEquals(10, days.size());
        assertEquals("2024-02-01", days.get(0).get("date"));
        assertEquals(0, ((Number) days.get(0).get("ordersPlaced")).intValue());
        assertEquals(1, ((Number) days.get(4).get("ordersPlaced")).intValue());
    }

    @Test
    void overviewComputesNetRevenueCancellationRateAndRepeatBuyers() throws Exception {
        UUID repeat = UUID.randomUUID(), once = UUID.randomUUID();
        for (int i = 0; i < 4; i++) svc.handle(event("OrderCreated", "order-service", "2023-03-0" + (i + 1) + "T06:00:00Z", "{}"));
        svc.handle(event("OrderCancelled", "order-service", "2023-03-05T06:00:00Z", "{}"));
        svc.handle(event("OrderPaid", "payment-service", "2023-03-02T06:00:00Z", "{\"total\":\"100.00\",\"userId\":\"" + repeat + "\"}"));
        svc.handle(event("OrderPaid", "payment-service", "2023-03-03T06:00:00Z", "{\"total\":\"300.00\",\"userId\":\"" + repeat + "\"}"));
        svc.handle(event("OrderPaid", "payment-service", "2023-03-04T06:00:00Z", "{\"total\":\"200.00\",\"userId\":\"" + once + "\"}"));
        svc.handle(event("RefundCompleted", "payment-service", "2023-03-06T06:00:00Z", "{\"amount\":\"50.00\"}"));
        Map<String, Object> o = svc.overview(admin, "2023-03-01", "2023-03-31");
        assertEquals(new BigDecimal("600.00"), o.get("revenue"));
        assertEquals(new BigDecimal("550.00"), o.get("netRevenue"));
        assertEquals(new BigDecimal("25.0"), o.get("cancellationRate"), "1 of 4 placed");
        assertEquals(2L, ((Number) o.get("buyers")).longValue());
        assertEquals(1L, ((Number) o.get("repeatBuyers")).longValue());
        assertEquals(new BigDecimal("200.00"), o.get("averageOrderValue"), "600 over 3 orders");
    }

    @Test
    void overviewForAnEmptyRangeHasNoDivisionByZero() {
        Map<String, Object> o = svc.overview(admin, "2000-01-01", "2000-01-31");
        assertEquals(0, ((BigDecimal) o.get("cancellationRate")).compareTo(BigDecimal.ZERO));
        assertEquals(0, ((BigDecimal) o.get("averageOrderValue")).compareTo(BigDecimal.ZERO));
        assertEquals(0L, ((Number) o.get("buyers")).longValue());
    }

    // ---- pulled order-item facts ----

    private JsonNode items(String... rows) throws Exception {
        return JSON.readTree("[" + String.join(",", rows) + "]");
    }

    private String item(UUID id, String order, String seller, String sku, int qty, String total, String at) {
        return "{\"orderItemId\":\"" + id + "\",\"orderNumber\":\"" + order + "\",\"sellerId\":\"" + seller + "\",\"sku\":\"" + sku + "\",\"quantity\":" + qty + ",\"lineTotal\":\"" + total + "\",\"deliveredAt\":\"" + at + "\"}";
    }

    @Test
    void pulledFactsAreStoredOnceAndRankedByRevenue() throws Exception {
        String sellerA = UUID.randomUUID().toString(), sellerB = UUID.randomUUID().toString();
        UUID i1 = UUID.randomUUID(), i2 = UUID.randomUUID(), i3 = UUID.randomUUID();
        // the same slice answer is returned for every 30-day window; idempotent inserts keep each item once
        when(orders.get(anyString(), eq(JsonNode.class))).thenReturn(items(
                item(i1, "ORD-A1", sellerA, "SKU-LOW", 1, "100.00", "2026-01-10T06:00:00Z"),
                item(i2, "ORD-A2", sellerA, "SKU-HIGH", 2, "900.00", "2026-01-11T06:00:00Z"),
                item(i3, "ORD-B1", sellerB, "SKU-HIGH", 1, "450.00", "2026-01-12T06:00:00Z")));
        jdbc.update("delete from analytics_cursors");
        jdbc.update("delete from order_item_facts");
        svc.pullFacts();
        svc.pullFacts();

        assertEquals(3, jdbc.queryForObject("select count(*) from order_item_facts", Integer.class));
        assertNotNull(jdbc.queryForObject("select cursor_at from analytics_cursors where name = 'order_items'", java.sql.Timestamp.class));

        List<Map<String, Object>> top = svc.products(admin, "2026-01-01", "2026-01-31", 10);
        assertEquals("SKU-HIGH", top.get(0).get("sku"));
        assertEquals(new BigDecimal("1350.00"), top.get(0).get("revenue"));
        assertEquals(3L, ((Number) top.get(0).get("units")).longValue());
        assertEquals(1, svc.products(admin, "2026-01-01", "2026-01-31", 0).size(), "a limit below 1 is raised to 1");
        assertEquals(2, svc.products(admin, "2026-01-01", "2026-01-31", 1000).size(), "a limit above 100 is capped, here there are only two SKUs");

        List<Map<String, Object>> sellers = svc.sellers(admin, "2026-01-01", "2026-01-31");
        assertEquals(sellerA, sellers.get(0).get("sellerId"));
        assertEquals(new BigDecimal("1000.00"), sellers.get(0).get("revenue"));
    }

    @Test
    void sellerDashboardOnlyShowsTheCallersOwnItems() throws Exception {
        UUID sellerUser = UUID.randomUUID();
        UUID mySeller = UUID.randomUUID(), otherSeller = UUID.randomUUID();
        when(seller.get(eq("/api/internal/seller/by-user/" + sellerUser), eq(AnalyticsService.SellerRef.class))).thenReturn(new AnalyticsService.SellerRef(mySeller));
        jdbc.update("delete from order_item_facts");
        jdbc.update("insert into order_item_facts values (?, 'ORD-M1', date '2022-05-10', ?, 'SKU-MINE', 2, 250.00)", UUID.randomUUID(), mySeller.toString());
        jdbc.update("insert into order_item_facts values (?, 'ORD-O1', date '2022-05-10', ?, 'SKU-THEIRS', 9, 9999.00)", UUID.randomUUID(), otherSeller.toString());
        Map<String, Object> d = svc.sellerDashboard(new AuthUser(sellerUser, "SELLER", List.of("SELLER")), "2022-05-01", "2022-05-31");
        assertEquals(new BigDecimal("250.00"), d.get("revenue"));
        assertEquals(2L, ((Number) d.get("units")).longValue());
        List<?> top = (List<?>) d.get("topProducts");
        assertEquals(1, top.size());
        assertEquals("SKU-MINE", ((Map<?, ?>) top.get(0)).get("sku"));
    }

    @Test
    void anUnreachableOrderServiceDoesNotBreakTheRefresh() {
        when(orders.get(anyString(), eq(JsonNode.class))).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "Order service is unavailable"));
        assertDoesNotThrow(svc::pullFacts);
    }

    // ---- customers ----

    @Test
    void customerReportListsTopSpendersAndCountsFirstTimeBuyers() throws Exception {
        UUID big = UUID.randomUUID(), small = UUID.randomUUID();
        svc.handle(event("OrderPaid", "payment-service", "2021-08-10T06:00:00Z", "{\"total\":\"900.00\",\"userId\":\"" + big + "\"}"));
        svc.handle(event("OrderPaid", "payment-service", "2021-08-11T06:00:00Z", "{\"total\":\"100.00\",\"userId\":\"" + small + "\"}"));
        Map<String, Object> r = svc.customers(admin, "2021-08-01", "2021-08-31", 5);
        List<?> top = (List<?>) r.get("topCustomers");
        assertEquals(2, top.size());
        assertEquals(big.toString(), String.valueOf(((Map<?, ?>) top.get(0)).get("userId")));
        assertEquals(2L, ((Number) r.get("newBuyers")).longValue());
    }

    // ---- CSV ----

    @Test
    void csvHasTheHeaderAndOneRowPerDay() throws Exception {
        svc.handle(event("OrderCreated", "order-service", "2020-09-02T06:00:00Z", "{}"));
        String csv = svc.dailyCsv(admin, "2020-09-01", "2020-09-03");
        String[] lines = csv.trim().split("\n");
        assertEquals("date,orders_placed,orders_paid,orders_cancelled,orders_delivered,revenue,refunds,returns_requested,tickets_opened", lines[0]);
        assertEquals(4, lines.length);
        assertTrue(lines[2].startsWith("2020-09-02,1,"));
    }
}
