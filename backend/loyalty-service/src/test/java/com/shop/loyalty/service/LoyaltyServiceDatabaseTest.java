package com.shop.loyalty.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.ConfigLookup;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * The points rules on a real PostgreSQL: earning and the hold period, first-in-first-out expiry and spending, refund take-backs,
 * redemptions (idempotent and race-safe), admin adjustments and the constraints behind them.
 * Only the other services (authorization, orders, pricing) and the live configuration are mocked; no Kafka consumer is started.
 */
class LoyaltyServiceDatabaseTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static JdbcTemplate jdbc; static DataSourceTransactionManager ptm;

    InternalClient authz = mock(InternalClient.class), orders = mock(InternalClient.class), pricing = mock(InternalClient.class);
    ConfigLookup config = mock(ConfigLookup.class);
    LoyaltyService svc;
    final Set<String> granted = new HashSet<>();
    final List<String> asked = new ArrayList<>();
    final List<Map<?, ?>> askedBodies = new ArrayList<>();
    final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @BeforeAll
    static void startDatabase() {
        PG.start();
        Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate();
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(ds); ptm = new DataSourceTransactionManager(ds);
    }

    @BeforeEach
    void setUp() {
        for (String t : new String[]{"loyalty_redemptions", "loyalty_transactions", "loyalty_accounts", "processed_events", "outbox_events"}) jdbc.update("delete from " + t);
        jdbc.update("delete from loyalty_rewards where created_by <> 'seed'");
        jdbc.update("update loyalty_rewards set status = 'ACTIVE'");
        asked.clear(); askedBodies.clear(); granted.clear(); granted.addAll(Set.of("MANAGE_PLATFORM_CONFIG", "MANAGE_USERS", "VIEW_REPORTS"));
        when(config.integer(anyString(), anyInt())).thenAnswer(inv -> inv.getArgument(1));
        svc = new LoyaltyService(jdbc, new TransactionTemplate(ptm), config, authz, orders, pricing, JSON, "");
        when(authz.post(anyString(), any(), eq(LoyaltyService.Decision.class))).thenAnswer(inv -> {
            Map<?, ?> body = inv.getArgument(1); String permission = (String) body.get("permission"); asked.add(permission); askedBodies.add(body);
            return new LoyaltyService.Decision(granted.contains(permission), "test", "p");
        });
        when(pricing.post(eq("/api/internal/pricing/coupons/issue"), any(), eq(Map.class))).thenAnswer(inv -> Map.of("validTo", Instant.now().plus(Duration.ofDays(30)).toString()));
    }

    // ---- helpers ----

    private static final Instant LONG_AGO = Instant.now().minus(Duration.ofDays(60));
    private UUID user() { return UUID.randomUUID(); }
    private int balance(UUID u) { return jdbc.queryForObject("select points_balance from loyalty_accounts where user_id = ?", Integer.class, u); }
    private int lifetime(UUID u) { return jdbc.queryForObject("select lifetime_points from loyalty_accounts where user_id = ?", Integer.class, u); }
    private long count(String from, String where, Object... args) { return jdbc.queryForObject("select count(*) from " + from + " where " + where, Long.class, args); }
    private int earnPoints(String order) { return jdbc.queryForObject("select points from loyalty_transactions where reference = ?", Integer.class, "ORDER:" + order); }
    private ApiException fails(Runnable r) { return assertThrows(ApiException.class, r::run); }
    private AuthUser asCustomer(UUID id) { return new AuthUser(id, "CUSTOMER", List.of("CUSTOMER")); }
    /** Delivers an order a long time ago and matures the points, so the customer holds amount x 5 / 100 usable points. */
    private void earned(UUID u, String order, String amount) { assertTrue(svc.recordEarn(u, order, new BigDecimal(amount), LONG_AGO)); svc.postMatured(); }
    private UUID reward(int cost) { return svc.createReward(admin, "Reward " + cost + "-" + UUID.randomUUID().toString().substring(0, 4), "desc", cost, new BigDecimal("40.00"), 30).id(); }
    private EventEnvelope event(String type, String source, Instant at, String data) throws Exception { return new EventEnvelope(UUID.randomUUID(), type, 1, at, source, UUID.randomUUID().toString(), JSON.readTree(data)); }
    private JsonNode order(UUID user, String number) throws Exception { return JSON.readTree("{\"order\":{\"userId\":\"" + user + "\",\"orderNumber\":\"" + number + "\"}}"); }

    // ---- rules ----

    @Test
    void pointsAreRoundedDownPerHundredRupees() {
        assertEquals(48, svc.pointsFor(new BigDecimal("965.47")));
        assertEquals(0, svc.pointsFor(new BigDecimal("19.99")));
        assertEquals(1, svc.pointsFor(new BigDecimal("20.00")));
        assertEquals(0, svc.pointsFor(BigDecimal.ZERO));
        assertEquals(5, svc.pointsFor(new BigDecimal("100")));
        assertEquals(50000, svc.pointsFor(new BigDecimal("1000000")));
    }

    @Test
    void theRateComesFromLiveConfigurationAndNeverGoesNegative() {
        when(config.integer("loyalty.points_per_100", 5)).thenReturn(10);
        assertEquals(96, svc.pointsFor(new BigDecimal("965.47")));
        when(config.integer("loyalty.points_per_100", 5)).thenReturn(0);
        assertEquals(0, svc.pointsFor(new BigDecimal("965.47")));
        when(config.integer("loyalty.points_per_100", 5)).thenReturn(-3);
        assertEquals(0, svc.per100());
    }

    @Test
    void holdAndExpiryPeriodsAreClamped() {
        when(config.integer("loyalty.hold_days", 7)).thenReturn(-2);
        assertEquals(0, svc.holdDays());
        when(config.integer("loyalty.expiry_days", 365)).thenReturn(0);
        assertEquals(1, svc.expiryDays(), "points always live at least a day");
        assertEquals(7, new LoyaltyService(jdbc, new TransactionTemplate(ptm), mockWithDefaults(), authz, orders, pricing, JSON, "").holdDays());
    }
    private ConfigLookup mockWithDefaults() { ConfigLookup c = mock(ConfigLookup.class); when(c.integer(anyString(), anyInt())).thenAnswer(inv -> inv.getArgument(1)); return c; }

    @Test
    void tiersChangeAtTheirThresholds() {
        assertEquals("BRONZE", svc.tier(0)); assertEquals("BRONZE", svc.tier(999)); assertEquals("SILVER", svc.tier(1000)); assertEquals("SILVER", svc.tier(4999)); assertEquals("GOLD", svc.tier(5000)); assertEquals("GOLD", svc.tier(1_000_000));
        when(config.integer("loyalty.silver_points", 1000)).thenReturn(100); when(config.integer("loyalty.gold_points", 5000)).thenReturn(200);
        assertEquals("BRONZE", svc.tier(99)); assertEquals("SILVER", svc.tier(100)); assertEquals("GOLD", svc.tier(200));
    }

    @Test
    void theRulesSummaryReflectsTheConfiguration() {
        when(config.integer("loyalty.points_per_100", 5)).thenReturn(8);
        Map<String, Object> r = svc.rules();
        assertEquals(8, r.get("pointsPer100")); assertEquals(7, r.get("holdDays")); assertEquals(365, r.get("expiryDays")); assertEquals(1000, r.get("silverAt")); assertEquals(5000, r.get("goldAt"));
    }

    // ---- accounts ----

    @Test
    void anAccountIsCreatedOnFirstUseAndReusedAfterwards() {
        UUID u = user();
        UUID first = svc.accountId(u);
        assertEquals(first, svc.accountId(u));
        assertEquals(1, count("loyalty_accounts", "user_id = ?", u));
        assertNotEquals(first, svc.accountId(user()));
    }

    @Test
    void parallelFirstRequestsStillCreateOneAccount() throws Exception {
        UUID u = user();
        List<Object> results = parallel(8, () -> svc.accountId(u));
        assertEquals(1, new HashSet<>(results).size(), "everyone got the same account id");
        assertTrue(results.get(0) instanceof UUID);
        assertEquals(1, count("loyalty_accounts", "user_id = ?", u));
    }

    @Test
    void aNewCustomerStartsAtBronzeWithNothing() {
        LoyaltyService.Account a = svc.account(user());
        assertEquals(0, a.pointsBalance()); assertEquals(0, a.lifetimePoints()); assertEquals("ACTIVE", a.status()); assertEquals("BRONZE", a.tier());
        assertEquals(0, a.pendingPoints()); assertEquals(0, a.expiringSoon()); assertNull(a.expiringSoonAt());
        assertEquals("SILVER", a.nextTier()); assertEquals(1000, a.pointsToNextTier());
    }

    @Test
    void theNextTierAndRemainingPointsFollowLifetimePoints() {
        UUID u = user(); svc.accountId(u);
        jdbc.update("update loyalty_accounts set lifetime_points = 1200 where user_id = ?", u);
        LoyaltyService.Account silver = svc.account(u);
        assertEquals("SILVER", silver.tier()); assertEquals("GOLD", silver.nextTier()); assertEquals(3800, silver.pointsToNextTier());
        jdbc.update("update loyalty_accounts set lifetime_points = 5000 where user_id = ?", u);
        LoyaltyService.Account gold = svc.account(u);
        assertEquals("GOLD", gold.tier()); assertNull(gold.nextTier()); assertNull(gold.pointsToNextTier());
    }

    @Test
    void pendingAndExpiringSoonPointsAreSummarised() {
        UUID u = user();
        earned(u, "ORD-A", "2000");   // 100 points, usable
        earned(u, "ORD-B", "1000");   // 50 points, usable
        jdbc.update("update loyalty_transactions set expires_at = now() + interval '10 days' where reference = 'ORDER:ORD-A'");
        jdbc.update("update loyalty_transactions set expires_at = now() + interval '5 days' where reference = 'ORDER:ORD-B'");
        svc.recordEarn(u, "ORD-C", new BigDecimal("600"), Instant.now());   // 30 points still in the hold period
        LoyaltyService.Account a = svc.account(u);
        assertEquals(150, a.pointsBalance()); assertEquals(30, a.pendingPoints()); assertEquals(150, a.expiringSoon());
        assertNotNull(a.expiringSoonAt());
        assertTrue(a.expiringSoonAt().isBefore(Instant.now().plus(Duration.ofDays(6))), "the earliest expiry is reported");
        jdbc.update("update loyalty_transactions set expires_at = now() + interval '45 days' where reference = 'ORDER:ORD-A'");
        assertEquals(50, svc.account(u).expiringSoon(), "points expiring after 30 days are not 'soon'");
    }

    // ---- transactions ----

    @Test
    void transactionsAreNewestFirstPagedAndFilteredByType() {
        UUID u = user();
        for (int i = 1; i <= 5; i++) { svc.adjust(admin, u, i * 10, "adjustment number " + i); }
        earned(u, "ORD-1", "1000");
        LoyaltyService.PageResult<LoyaltyService.Tx> all = svc.transactions(u, null, 0, 15);
        assertEquals(6, all.total());
        assertEquals("EARN", all.items().get(0).type(), "the most recent is first");
        assertEquals("adjustment number 5", all.items().get(1).note());
        LoyaltyService.PageResult<LoyaltyService.Tx> p2 = svc.transactions(u, null, 1, 4);
        assertEquals(2, p2.items().size()); assertEquals(2, p2.totalPages()); assertEquals(1, p2.page());
        assertEquals(5, svc.transactions(u, "adjust", 0, 15).total(), "the type filter ignores case");
        assertEquals(1, svc.transactions(u, "EARN", 0, 15).total());
        assertEquals(6, svc.transactions(u, "  ", 0, 15).total(), "a blank filter means no filter");
        assertEquals(0, svc.transactions(u, "REDEEM", 0, 15).total());
        assertEquals(0, svc.transactions(u, "REDEEM", 0, 15).totalPages());
    }

    @Test
    void transactionPagingIsClamped() {
        UUID u = user();
        for (int i = 0; i < 3; i++) svc.adjust(admin, u, 1 + i, "adjustment " + i);
        assertEquals(1, svc.transactions(u, null, 0, 0).size());
        assertEquals(1, svc.transactions(u, null, 0, -9).size());
        assertEquals(50, svc.transactions(u, null, 0, 9999).size());
        assertEquals(0, svc.transactions(u, null, -4, 15).page());
        assertTrue(svc.transactions(u, null, 99, 15).items().isEmpty());
    }

    @Test
    void customersNeverSeeEachOthersTransactions() {
        UUID a = user(), b = user();
        svc.adjust(admin, a, 10, "for customer a"); svc.adjust(admin, b, 20, "for customer b");
        assertEquals(List.of("for customer a"), svc.transactions(a, null, 0, 15).items().stream().map(LoyaltyService.Tx::note).toList());
        assertEquals(List.of("for customer b"), svc.transactions(b, null, 0, 15).items().stream().map(LoyaltyService.Tx::note).toList());
    }

    // ---- earning ----

    @Test
    void anEarnIsPendingUntilTheHoldPeriodEnds() {
        UUID u = user(); Instant delivered = Instant.parse("2026-03-01T10:00:00Z");
        when(config.integer("loyalty.hold_days", 7)).thenReturn(3);
        assertTrue(svc.recordEarn(u, "ORD-9", new BigDecimal("965.47"), delivered));
        Map<String, Object> row = jdbc.queryForMap("select * from loyalty_transactions where reference = 'ORDER:ORD-9'");
        assertEquals("EARN", row.get("type")); assertEquals("PENDING", row.get("status")); assertEquals(48, row.get("points")); assertEquals(0, row.get("remaining")); assertEquals("ORD-9", row.get("order_number")); assertEquals("Order ORD-9 delivered", row.get("note"));
        assertEquals(Instant.parse("2026-03-04T10:00:00Z"), ((java.sql.Timestamp) row.get("eligible_at")).toInstant());
        assertEquals(0, balance(u));
    }

    @Test
    void anOrderWorthLessThanOnePointCreatesNothingAtAll() {
        UUID u = user();
        assertFalse(svc.recordEarn(u, "ORD-LOW", new BigDecimal("19.99"), Instant.now()));
        assertEquals(0, count("loyalty_transactions", "true"));
        assertEquals(0, count("loyalty_accounts", "user_id = ?", u), "not even an account is created");
    }

    @Test
    void maturedPointsAreMovedToTheBalanceOnceWithAnEventAndAnExpiryDate() {
        UUID u = user();
        when(config.integer("loyalty.expiry_days", 365)).thenReturn(30);
        svc.recordEarn(u, "ORD-1", new BigDecimal("2000"), LONG_AGO);
        svc.recordEarn(u, "ORD-2", new BigDecimal("2000"), Instant.now());   // still held
        svc.postMatured(); svc.postMatured();
        assertEquals(100, balance(u)); assertEquals(100, lifetime(u));
        Map<String, Object> posted = jdbc.queryForMap("select * from loyalty_transactions where reference = 'ORDER:ORD-1'");
        assertEquals("POSTED", posted.get("status")); assertEquals(100, posted.get("remaining")); assertNotNull(posted.get("posted_at"));
        Instant expires = ((java.sql.Timestamp) posted.get("expires_at")).toInstant();
        assertTrue(expires.isAfter(Instant.now().plus(Duration.ofDays(29))) && expires.isBefore(Instant.now().plus(Duration.ofDays(31))), "expires in the configured 30 days");
        assertEquals("PENDING", jdbc.queryForObject("select status from loyalty_transactions where reference = 'ORDER:ORD-2'", String.class));
        assertEquals(1, count("outbox_events", "event_type = 'LoyaltyPointsEarned'"), "posted twice, announced once");
        Map<String, Object> payload = jdbc.queryForObject("select payload::text from outbox_events where event_type = 'LoyaltyPointsEarned'", (r, i) -> { try { return JSON.readValue(r.getString(1), Map.class); } catch (Exception e) { throw new IllegalStateException(e); } });
        assertEquals(u.toString(), payload.get("userId")); assertEquals(100, payload.get("points"));
    }

    // ---- expiry ----

    @Test
    void onlyThePartThatWasNotSpentExpires() {
        UUID u = user();
        earned(u, "ORD-1", "2000");   // 100 points
        jdbc.update("update loyalty_transactions set remaining = 40 where reference = 'ORDER:ORD-1'");   // 60 already spent
        jdbc.update("update loyalty_accounts set points_balance = 40 where user_id = ?", u);
        jdbc.update("update loyalty_transactions set expires_at = now() - interval '1 hour' where reference = 'ORDER:ORD-1'");
        svc.expire();
        assertEquals(0, balance(u));
        assertEquals(-40, jdbc.queryForObject("select points from loyalty_transactions where type = 'EXPIRE'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select remaining from loyalty_transactions where reference = 'ORDER:ORD-1'", Integer.class));
        assertEquals(100, lifetime(u), "lifetime points never go down");
    }

    @Test
    void pointsThatHaveNotExpiredOrAreStillPendingAreLeftAlone() {
        UUID u = user();
        earned(u, "ORD-1", "2000");
        svc.recordEarn(u, "ORD-2", new BigDecimal("2000"), Instant.now());
        jdbc.update("update loyalty_transactions set expires_at = now() + interval '1 hour' where reference = 'ORDER:ORD-1'");
        svc.expire();
        assertEquals(100, balance(u));
        assertEquals(0, count("loyalty_transactions", "type = 'EXPIRE'"));
    }

    @Test
    void expiryNeverTakesTheBalanceBelowZero() {
        UUID u = user();
        earned(u, "ORD-1", "2000");
        jdbc.update("update loyalty_accounts set points_balance = 30 where user_id = ?", u);   // out of step with the earn on purpose
        jdbc.update("update loyalty_transactions set expires_at = now() - interval '1 hour' where reference = 'ORDER:ORD-1'");
        svc.expire();
        assertEquals(0, balance(u));
    }

    // ---- events ----

    @Test
    void aDeliveredOrderEventCreatesOnePendingEarnAndIsRecordedAsProcessed() throws Exception {
        UUID u = user(); Instant at = Instant.parse("2026-03-01T10:00:00Z");
        EventEnvelope e = event("OrderDelivered", "order-service", at, "{\"userId\":\"" + u + "\",\"orderNumber\":\"ORD-77\",\"total\":\"1000.00\"}");
        svc.handle(e); svc.handle(e);
        assertEquals(1, count("loyalty_transactions", "reference = 'ORDER:ORD-77'"));
        assertEquals(50, earnPoints("ORD-77"));
        assertEquals(at.plus(Duration.ofDays(7)), jdbc.queryForObject("select eligible_at from loyalty_transactions where reference = 'ORDER:ORD-77'", java.sql.Timestamp.class).toInstant());
        assertEquals(1, count("processed_events", "event_id = ?", e.eventId()));
        svc.handle(event("OrderDelivered", "order-service", at, "{\"userId\":\"" + u + "\",\"orderNumber\":\"ORD-77\",\"total\":\"1000.00\"}"));
        assertEquals(1, count("loyalty_transactions", "reference = 'ORDER:ORD-77'"), "a different event for the same order still earns once");
    }

    @Test
    void deliveredEventsMissingTheirFieldsAreIgnoredWithoutError() throws Exception {
        UUID u = user();
        for (String data : List.of("{}", "{\"userId\":\"" + u + "\",\"orderNumber\":\"ORD-1\"}", "{\"userId\":\"" + u + "\",\"total\":\"100\"}", "{\"orderNumber\":\"ORD-1\",\"total\":\"100\"}", "{\"userId\":null,\"orderNumber\":\"ORD-1\",\"total\":\"100\"}"))
            assertDoesNotThrow(() -> svc.handle(event("OrderDelivered", "order-service", Instant.now(), data)));
        assertEquals(0, count("loyalty_transactions", "true"));
    }

    @Test
    void anUnreadableDeliveredEventIsRetryableBecauseItsProcessedMarkIsRemoved() throws Exception {
        EventEnvelope bad = event("OrderDelivered", "order-service", Instant.now(), "{\"userId\":\"" + user() + "\",\"orderNumber\":\"ORD-1\",\"total\":\"abc\"}");
        assertThrows(NumberFormatException.class, () -> svc.handle(bad));
        assertEquals(0, count("processed_events", "event_id = ?", bad.eventId()));
        EventEnvelope badUser = event("OrderDelivered", "order-service", Instant.now(), "{\"userId\":\"not-a-uuid\",\"orderNumber\":\"ORD-1\",\"total\":\"100\"}");
        assertThrows(IllegalArgumentException.class, () -> svc.handle(badUser));
        assertEquals(0, count("processed_events", "event_id = ?", badUser.eventId()));
    }

    @Test
    void otherEventTypesAndRefundsAnnouncedByTheReturnsServiceAreIgnored() throws Exception {
        svc.handle(event("OrderCreated", "order-service", Instant.now(), "{}"));
        EventEnvelope fromReturns = event("RefundCompleted", "returns-service", Instant.now(), "{\"orderId\":\"o1\",\"amount\":\"100\"}");
        svc.handle(fromReturns);
        assertEquals(0, count("processed_events", "true"));
        verifyNoInteractions(orders);
    }

    @Test
    void aRefundFromThePaymentServiceTakesBackThePointsOnceByRefundId() throws Exception {
        UUID u = user(); earned(u, "ORD-5", "2000");   // 100 points
        when(orders.get("/api/internal/orders/o5", JsonNode.class)).thenReturn(order(u, "ORD-5"));
        EventEnvelope e = event("RefundCompleted", "payment-service", Instant.now(), "{\"orderId\":\"o5\",\"amount\":\"500.00\",\"refundId\":\"rf-1\"}");
        svc.handle(e); svc.handle(e);
        assertEquals(75, balance(u));
        assertEquals(1, count("loyalty_transactions", "type = 'REVERSE' and reference = 'REFUND:rf-1'"));
        svc.handle(event("RefundCompleted", "payment-service", Instant.now(), "{\"orderId\":\"o5\",\"amount\":\"500.00\",\"refundId\":\"rf-1\"}"));   // same refund announced again under a new event id
        assertEquals(75, balance(u));
        svc.handle(event("RefundCompleted", "payment-service", Instant.now(), "{\"orderId\":\"o5\",\"amount\":\"500.00\",\"refundId\":\"rf-2\"}"));   // a second, separate refund
        assertEquals(50, balance(u));
    }

    @Test
    void aRefundWithoutARefundIdFallsBackToTheEventId() throws Exception {
        UUID u = user(); earned(u, "ORD-5", "2000");
        when(orders.get("/api/internal/orders/o5", JsonNode.class)).thenReturn(order(u, "ORD-5"));
        EventEnvelope e = event("RefundCompleted", "payment-service", Instant.now(), "{\"orderId\":\"o5\",\"amount\":\"400\"}");
        svc.handle(e);
        assertEquals(1, count("loyalty_transactions", "reference = ?", "REFUND:" + e.eventId()));
        assertEquals(80, balance(u));
    }

    @Test
    void refundEventsWithoutAnOrderOrAmountDoNothing() throws Exception {
        svc.handle(event("RefundCompleted", "payment-service", Instant.now(), "{\"amount\":\"100\"}"));
        svc.handle(event("RefundCompleted", "payment-service", Instant.now(), "{\"orderId\":\"o5\"}"));
        verifyNoInteractions(orders);
        assertEquals(0, count("loyalty_transactions", "true"));
    }

    @Test
    void whenTheOrderServiceIsDownARefundEventCanBeRetried() throws Exception {
        UUID u = user(); earned(u, "ORD-5", "2000");
        EventEnvelope e = event("RefundCompleted", "payment-service", Instant.now(), "{\"orderId\":\"o5\",\"amount\":\"500\",\"refundId\":\"rf-9\"}");
        when(orders.get("/api/internal/orders/o5", JsonNode.class)).thenThrow(ApiException.notFound("DOWN", "order service unavailable"));
        assertThrows(ApiException.class, () -> svc.handle(e));
        assertEquals(0, count("processed_events", "event_id = ?", e.eventId()));
        assertEquals(100, balance(u));
        doReturn(order(u, "ORD-5")).when(orders).get("/api/internal/orders/o5", JsonNode.class);
        svc.handle(e);
        assertEquals(75, balance(u));
    }

    // ---- refunds ----

    @Test
    void aRefundBeforeThePointsMatureShrinksThenCancelsThePendingEarn() {
        UUID u = user();
        svc.recordEarn(u, "ORD-4", new BigDecimal("2000"), Instant.now());   // 100 pending
        svc.reverseForRefund(u, "ORD-4", new BigDecimal("800"), "r1");        // 40 back
        assertEquals(60, earnPoints("ORD-4"));
        assertEquals("PENDING", jdbc.queryForObject("select status from loyalty_transactions where reference = 'ORDER:ORD-4'", String.class));
        svc.reverseForRefund(u, "ORD-4", new BigDecimal("1200"), "r2");       // the remaining 60
        Map<String, Object> row = jdbc.queryForMap("select status, note from loyalty_transactions where reference = 'ORDER:ORD-4'");
        assertEquals("CANCELLED", row.get("status")); assertEquals("Order refunded before the points were released", row.get("note"));
        svc.postMatured();
        assertEquals(0, balance(u), "a cancelled earn never reaches the balance");
        assertEquals(0, count("loyalty_transactions", "type = 'REVERSE'"));
    }

    @Test
    void aRefundAfterMaturityTakesPointsFromTheBalanceAndTheEarnsUnspentPart() {
        UUID u = user(); earned(u, "ORD-4", "2000");
        svc.reverseForRefund(u, "ORD-4", new BigDecimal("500"), "r1");
        assertEquals(75, balance(u));
        assertEquals(75, jdbc.queryForObject("select remaining from loyalty_transactions where reference = 'ORDER:ORD-4'", Integer.class));
        Map<String, Object> rev = jdbc.queryForMap("select * from loyalty_transactions where type = 'REVERSE'");
        assertEquals(-25, rev.get("points")); assertEquals("REFUND:r1", rev.get("reference")); assertEquals("ORD-4", rev.get("order_number")); assertEquals("POSTED", rev.get("status"));
        assertEquals(100, lifetime(u), "lifetime points are a record of what was earned and are not reduced");
    }

    @Test
    void aRefundCannotTakeMoreThanTheCustomerStillHas() {
        UUID u = user(); earned(u, "ORD-4", "2000");
        svc.adjust(admin, u, -90, "customer spent most of it");   // 10 left
        svc.reverseForRefund(u, "ORD-4", new BigDecimal("2000"), "r1");   // would take 100
        assertEquals(0, balance(u));
        assertEquals(-10, jdbc.queryForObject("select points from loyalty_transactions where type = 'REVERSE'", Integer.class), "only what was left is taken back");
        svc.reverseForRefund(u, "ORD-4", new BigDecimal("2000"), "r2");
        assertEquals(1, count("loyalty_transactions", "type = 'REVERSE'"), "with nothing left no further reversal is recorded");
    }

    @Test
    void refundsThatEarnedNothingOrHaveNoMatchingEarnChangeNothing() {
        UUID u = user(); earned(u, "ORD-4", "2000");
        svc.reverseForRefund(u, "ORD-4", new BigDecimal("19.99"), "tiny");
        svc.reverseForRefund(u, "ORD-UNKNOWN", new BigDecimal("500"), "x");
        svc.reverseForRefund(user(), "ORD-4", new BigDecimal("500"), "someone-else");
        assertEquals(100, balance(u));
        assertEquals(0, count("loyalty_transactions", "type = 'REVERSE'"));
        UUID fresh = user();
        svc.reverseForRefund(fresh, "ORD-4", new BigDecimal("19.99"), "no-points");
        assertEquals(0, count("loyalty_accounts", "user_id = ?", fresh), "a refund too small to matter creates no account");
    }

    // ---- rewards ----

    @Test
    void theSeededRewardsAreListedCheapestFirstAndInactiveOnesOnlyForAdmins() {
        List<LoyaltyService.Reward> active = svc.rewards(true);
        assertEquals(List.of(500, 1000, 2500), active.stream().map(LoyaltyService.Reward::pointsCost).toList());
        jdbc.update("update loyalty_rewards set status = 'INACTIVE' where points_cost = 1000");
        assertEquals(List.of(500, 2500), svc.rewards(true).stream().map(LoyaltyService.Reward::pointsCost).toList());
        assertEquals(3, svc.rewards(false).size());
        assertEquals("COUPON_FIXED", active.get(0).rewardType());
    }

    @Test
    void creatingARewardTrimsTheNameRoundsTheValueAndRecordsTheCreator() {
        LoyaltyService.Reward r = svc.createReward(admin, "  Rs 10 off  ", "tiny", 100, new BigDecimal("10.005"), 15);
        assertEquals("Rs 10 off", r.name()); assertEquals(new BigDecimal("10.01"), r.value()); assertEquals(100, r.pointsCost()); assertEquals(15, r.validDays()); assertEquals("ACTIVE", r.status()); assertEquals("tiny", r.description());
        assertEquals(admin.userId().toString(), jdbc.queryForObject("select created_by from loyalty_rewards where id = ?", String.class, r.id()));
        assertEquals("MANAGE_PLATFORM_CONFIG", asked.get(0));
    }

    @Test
    void rewardManagementNeedsThePermission() {
        granted.clear();
        assertEquals(HttpStatus.FORBIDDEN, fails(() -> svc.createReward(admin, "Nope", "x", 100, BigDecimal.TEN, 5)).status());
        assertEquals("PERMISSION_DENIED", fails(() -> svc.setRewardStatus(admin, UUID.randomUUID(), "INACTIVE")).code());
        assertEquals(0, count("loyalty_rewards", "created_by <> 'seed'"));
        when(authz.post(anyString(), any(), eq(LoyaltyService.Decision.class))).thenReturn(null);
        granted.add("MANAGE_PLATFORM_CONFIG");
        assertEquals("PERMISSION_DENIED", fails(() -> svc.createReward(admin, "Nope", "x", 100, BigDecimal.TEN, 5)).code(), "no answer from the authorization service means no access");
    }

    @Test
    void aRewardCanBeSwitchedOffAndOnAndAnUnknownOneIs404() {
        UUID id = reward(300);
        assertEquals("INACTIVE", svc.setRewardStatus(admin, id, "INACTIVE").status());
        assertFalse(svc.rewards(true).stream().anyMatch(x -> x.id().equals(id)));
        assertEquals("ACTIVE", svc.setRewardStatus(admin, id, "ACTIVE").status());
        ApiException e = fails(() -> svc.setRewardStatus(admin, UUID.randomUUID(), "ACTIVE"));
        assertEquals("REWARD_NOT_FOUND", e.code()); assertEquals(HttpStatus.NOT_FOUND, e.status());
    }

    // ---- redemption ----

    @Test
    void redeemingSpendsPointsOldestFirstAndIssuesACoupon() {
        UUID u = user();
        earned(u, "ORD-OLD", "4000");   // 200 points
        earned(u, "ORD-NEW", "8000");   // 400 points
        jdbc.update("update loyalty_transactions set expires_at = now() + interval '10 days' where reference = 'ORDER:ORD-OLD'");
        jdbc.update("update loyalty_transactions set expires_at = now() + interval '200 days' where reference = 'ORDER:ORD-NEW'");
        UUID rw = reward(500);
        LoyaltyService.Redemption r = svc.redeem(u, rw, "key-0001-abc");
        assertEquals(100, r.newBalance()); assertEquals(500, r.points()); assertEquals(new BigDecimal("40.00"), r.value());
        assertTrue(r.couponCode().matches("LOY\\d{9}"), r.couponCode());
        assertEquals(0, jdbc.queryForObject("select remaining from loyalty_transactions where reference = 'ORDER:ORD-OLD'", Integer.class), "the earn that expires first is spent first");
        assertEquals(100, jdbc.queryForObject("select remaining from loyalty_transactions where reference = 'ORDER:ORD-NEW'", Integer.class));
        Map<String, Object> spend = jdbc.queryForMap("select * from loyalty_transactions where type = 'REDEEM'");
        assertEquals(-500, spend.get("points")); assertEquals("REDEEM:key-0001-abc", spend.get("reference")); assertTrue(((String) spend.get("note")).startsWith("Redeemed: Reward 500"));
        assertEquals(1, count("loyalty_redemptions", "coupon_code = ? and points = 500", r.couponCode()));
        assertEquals(1, count("outbox_events", "event_type = 'LoyaltyPointsRedeemed'"));
        assertEquals(600, lifetime(u), "spending does not reduce lifetime points");
    }

    @Test
    void theCouponIsIssuedByThePricingServiceForTheRewardsValueAndValidity() {
        UUID u = user(); earned(u, "ORD-1", "10000");   // 500
        LoyaltyService.Redemption r = svc.redeem(u, reward(500), "key-0002-abc");
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(pricing).post(eq("/api/internal/pricing/coupons/issue"), body.capture(), eq(Map.class));
        Map<?, ?> m = (Map<?, ?>) body.getValue();
        assertEquals(r.couponCode(), m.get("code")); assertEquals(new BigDecimal("40.00"), m.get("amount")); assertEquals(30, m.get("validDays")); assertTrue(((String) m.get("description")).startsWith("Loyalty reward: Reward 500"));
        assertTrue(r.validTo().isAfter(Instant.now().plus(Duration.ofDays(29))));
    }

    @Test
    void aRepeatedRequestWithTheSameKeyReturnsTheOriginalCouponAndChargesOnce() {
        UUID u = user(); earned(u, "ORD-1", "20000");   // 1000
        UUID rw = reward(500);
        LoyaltyService.Redemption first = svc.redeem(u, rw, "key-0003-abc"), again = svc.redeem(u, rw, "key-0003-abc");
        assertEquals(first.couponCode(), again.couponCode()); assertEquals(500, again.newBalance()); assertEquals(500, balance(u));
        assertEquals(1, count("loyalty_transactions", "type = 'REDEEM'"));
        verify(pricing, times(1)).post(anyString(), any(), eq(Map.class));
        LoyaltyService.Redemption other = svc.redeem(u, rw, "key-0004-abc");
        assertNotEquals(first.couponCode(), other.couponCode(), "a new key is a new redemption");
        assertEquals(0, balance(u));
    }

    @Test
    void aKeyAlreadyUsedByAnotherCustomerIsRefusedInsteadOfRetriedForever() {
        UUID a = user(), b = user(); earned(a, "ORD-A", "10000"); earned(b, "ORD-B", "10000");
        UUID rw = reward(500);
        LoyaltyService.Redemption ra = svc.redeem(a, rw, "shared-key-1");
        ApiException e = fails(() -> svc.redeem(b, rw, "shared-key-1"));
        assertEquals("IDEMPOTENCY_KEY_IN_USE", e.code()); assertEquals(HttpStatus.CONFLICT, e.status());
        assertEquals(0, balance(a)); assertEquals(500, balance(b), "the other customer is not charged and gets nothing");
        assertEquals(1, count("loyalty_redemptions", "true"));
        assertEquals(ra.couponCode(), svc.redeem(a, rw, "shared-key-1").couponCode(), "the owner of the key can still replay it");
        assertEquals(0, svc.redeem(b, rw, "shared-key-2").newBalance(), "and the other customer can simply use a fresh key");
    }

    @Test
    void youCanRedeemWithExactlyEnoughPointsButNotOneFewer() {
        UUID exact = user(), short1 = user(); earned(exact, "ORD-E", "10000"); earned(short1, "ORD-S", "9980");   // 500 and 499
        UUID rw = reward(500);
        assertEquals(0, svc.redeem(exact, rw, "key-exact-1").newBalance());
        ApiException e = fails(() -> svc.redeem(short1, rw, "key-short-1"));
        assertEquals("INSUFFICIENT_POINTS", e.code()); assertEquals(HttpStatus.CONFLICT, e.status()); assertEquals("You need 500 points for this reward", e.getMessage());
        assertEquals(499, balance(short1));
        verify(pricing, times(1)).post(anyString(), any(), eq(Map.class));   // no coupon was issued for the refused request
        assertEquals(0, count("loyalty_transactions", "type = 'REDEEM' and account_id = ?", svc.accountId(short1)));
    }

    @Test
    void inactiveAndUnknownRewardsCannotBeRedeemed() {
        UUID u = user(); earned(u, "ORD-1", "10000");
        UUID rw = reward(100); svc.setRewardStatus(admin, rw, "INACTIVE");
        assertEquals("REWARD_INACTIVE", fails(() -> svc.redeem(u, rw, "key-inact-1")).code());
        assertEquals("REWARD_NOT_FOUND", fails(() -> svc.redeem(u, UUID.randomUUID(), "key-inact-2")).code());
        assertEquals(500, balance(u));
        verifyNoInteractions(pricing);
    }

    @Test
    void aSuspendedAccountCannotSpendAndKeepsItsPoints() {
        UUID u = user(); earned(u, "ORD-1", "10000");
        jdbc.update("update loyalty_accounts set status = 'SUSPENDED' where user_id = ?", u);
        assertEquals(HttpStatus.CONFLICT, fails(() -> svc.redeem(u, reward(100), "key-susp-1")).status());
        assertEquals(500, balance(u));
        assertEquals(0, count("loyalty_transactions", "type = 'REDEEM'"));
        assertEquals(0, count("loyalty_redemptions", "true"));
    }

    @Test
    void ifThePricingServiceFailsNoPointsAreSpent() {
        UUID u = user(); earned(u, "ORD-1", "10000");
        when(pricing.post(eq("/api/internal/pricing/coupons/issue"), any(), eq(Map.class))).thenThrow(ApiException.conflict("PRICING_DOWN", "pricing unavailable"));
        assertEquals("PRICING_DOWN", fails(() -> svc.redeem(u, reward(100), "key-down-001")).code());
        assertEquals(500, balance(u));
        assertEquals(0, count("loyalty_transactions", "type = 'REDEEM'"));
    }

    @Test
    void twoDifferentRequestsCannotSpendTheSamePointsTwice() throws Exception {
        UUID u = user(); earned(u, "ORD-1", "10000");   // exactly one reward's worth
        UUID rw = reward(500);
        List<Object> results = parallel(2, () -> svc.redeem(u, rw, "key-" + UUID.randomUUID()), () -> svc.redeem(u, rw, "key-" + UUID.randomUUID()));
        long ok = results.stream().filter(r -> r instanceof LoyaltyService.Redemption).count();
        assertEquals(1, ok, "exactly one request wins: " + results);
        assertTrue(results.stream().filter(r -> !(r instanceof LoyaltyService.Redemption)).allMatch(r -> r instanceof ApiException a && a.code().equals("INSUFFICIENT_POINTS")));
        assertEquals(0, balance(u));
        assertEquals(1, count("loyalty_transactions", "type = 'REDEEM'"));
        assertEquals(1, count("loyalty_redemptions", "true"));
    }

    @Test
    void theSameRequestSentTwiceAtOnceIsServedOnceWhenThereAreEnoughPoints() throws Exception {
        UUID u = user(); earned(u, "ORD-1", "20000");   // 1000 points, reward costs 500
        UUID rw = reward(500);
        List<Object> results = parallel(2, () -> svc.redeem(u, rw, "key-same-parallel"), () -> svc.redeem(u, rw, "key-same-parallel"));
        assertTrue(results.stream().allMatch(r -> r instanceof LoyaltyService.Redemption), results.toString());
        assertEquals(1, results.stream().map(r -> ((LoyaltyService.Redemption) r).couponCode()).distinct().count(), "both callers get the same coupon");
        assertEquals(500, balance(u));
        assertEquals(1, count("loyalty_transactions", "type = 'REDEEM'"));
    }

    // ---- admin ----

    @Test
    void aPositiveAdjustmentAddsSpendablePointsThatExpireAndAreAnnounced() {
        UUID u = user();
        LoyaltyService.Account a = svc.adjust(admin, u, 120, "Goodwill after a delay");
        assertEquals(120, a.pointsBalance()); assertEquals(120, a.lifetimePoints());
        Map<String, Object> row = jdbc.queryForMap("select * from loyalty_transactions where type = 'ADJUST'");
        assertEquals(120, row.get("points")); assertEquals(120, row.get("remaining")); assertEquals("POSTED", row.get("status")); assertEquals("Goodwill after a delay", row.get("note")); assertEquals(admin.userId().toString(), row.get("created_by")); assertNotNull(row.get("expires_at"));
        assertTrue(((String) row.get("reference")).startsWith("ADJUST:"));
        assertEquals(1, count("outbox_events", "event_type = 'LoyaltyPointsAdjusted'"));
        assertEquals("MANAGE_PLATFORM_CONFIG", asked.get(0));
    }

    @Test
    void aNegativeAdjustmentRemovesPointsWithoutTouchingLifetimeAndNeverGoesBelowZero() {
        UUID u = user(); svc.adjust(admin, u, 100, "starting points");
        LoyaltyService.Account a = svc.adjust(admin, u, -30, "correcting a mistake");
        assertEquals(70, a.pointsBalance()); assertEquals(100, a.lifetimePoints());
        Map<String, Object> row = jdbc.queryForMap("select * from loyalty_transactions where points = -30");
        assertEquals(0, row.get("remaining")); assertNull(row.get("expires_at"));
        ApiException e = fails(() -> svc.adjust(admin, u, -71, "too much to remove"));
        assertEquals("INSUFFICIENT_POINTS", e.code()); assertEquals("The customer only has 70 points", e.getMessage());
        assertEquals(70, balance(u));
        assertEquals(0, count("loyalty_transactions", "points = -71"), "the refused adjustment left no record");
        assertEquals(0, svc.adjust(admin, u, -70, "remove the rest").pointsBalance(), "removing exactly the balance is allowed");
    }

    @Test
    void adjustingWithoutPermissionChangesNothing() {
        UUID u = user(); granted.clear();
        assertEquals("PERMISSION_DENIED", fails(() -> svc.adjust(admin, u, 50, "not allowed here")).code());
        assertEquals(0, count("loyalty_accounts", "user_id = ?", u));
        assertEquals(0, count("loyalty_transactions", "true"));
    }

    @Test
    void aZeroAdjustmentIsRejectedByTheDatabaseEvenIfTheApiCheckWereBypassed() {
        assertThrows(DataIntegrityViolationException.class, () -> svc.adjust(admin, user(), 0, "should never be stored"));
        assertEquals(0, count("loyalty_transactions", "true"));
    }

    @Test
    void anAdminLookupShowsTheAccountAndRecentTransactionsForCustomersOnly() {
        UUID u = user(); svc.adjust(admin, u, 10, "first adjustment");
        asked.clear(); askedBodies.clear();
        Map<String, Object> view = svc.accountForAdmin(admin, u);
        assertEquals(10, ((LoyaltyService.Account) view.get("account")).pointsBalance());
        assertEquals(1, ((LoyaltyService.PageResult<?>) view.get("transactions")).total());
        assertEquals("MANAGE_USERS", asked.get(0));
        assertEquals(Map.of("target.userType", "CUSTOMER"), askedBodies.get(0).get("context"));
        granted.remove("MANAGE_USERS");
        assertEquals("PERMISSION_DENIED", fails(() -> svc.accountForAdmin(admin, u)).code());
    }

    @Test
    void theStatisticsAddUpEveryKindOfMovement() {
        UUID a = user(), b = user(), c = user();
        earned(a, "ORD-A", "1000");                                     // 50 posted
        jdbc.update("update loyalty_transactions set expires_at = now() - interval '1 day' where reference = 'ORDER:ORD-A'");
        svc.expire();                                                    // 50 expired
        svc.recordEarn(b, "ORD-B", new BigDecimal("2000"), Instant.now());   // 100 pending
        earned(c, "ORD-C", "12000");                                     // 600 posted
        svc.redeem(c, reward(500), "key-stats-001");                     // 500 redeemed
        Map<String, Object> s = svc.stats(admin);
        assertEquals(3L, s.get("accounts")); assertEquals(100L, s.get("pointsOutstanding")); assertEquals(650L, s.get("pointsEarned")); assertEquals(500L, s.get("pointsRedeemed")); assertEquals(50L, s.get("pointsExpired")); assertEquals(100L, s.get("pendingPoints"));
        granted.clear();
        assertEquals(HttpStatus.FORBIDDEN, fails(() -> svc.stats(admin)).status());
    }

    @Test
    void theAccountSearchMatchesAUserIdPrefixAndOrdersByLifetimePoints() {
        UUID a = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001"), b = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002"), c = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000003");
        svc.adjust(admin, a, 10, "small account"); svc.adjust(admin, b, 500, "bigger account"); svc.adjust(admin, c, 50, "other account");
        LoyaltyService.PageResult<Map<String, Object>> all = svc.accounts(admin, null, 0, 15);
        assertEquals(3, all.total());
        assertEquals(List.of(b, c, a), all.items().stream().map(m -> (UUID) m.get("userId")).toList());
        assertEquals(500, all.items().get(0).get("pointsBalance"));
        assertEquals(2, svc.accounts(admin, "aaaaaaaa", 0, 15).total());
        assertEquals(1, svc.accounts(admin, "  bbbb ", 0, 15).total(), "the search text is trimmed");
        assertEquals(3, svc.accounts(admin, "   ", 0, 15).total(), "blank means everyone");
        assertEquals(0, svc.accounts(admin, "zzzz", 0, 15).total());
        assertEquals(1, svc.accounts(admin, null, 0, 0).size());
        assertEquals(1, svc.accounts(admin, null, 1, 2).items().size(), "page 2 of size 2 holds the last account");
        granted.remove("MANAGE_USERS");
        assertEquals("PERMISSION_DENIED", fails(() -> svc.accounts(admin, null, 0, 15)).code());
    }

    // ---- schema rules ----

    @Test
    void theDatabaseRefusesBrokenPointRecords() {
        UUID u = user(); UUID acc = svc.accountId(u);
        String insert = "insert into loyalty_transactions (account_id, type, points, status, reference) values (?, ?, ?, ?, ?)";
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, acc, "EARN", 0, "POSTED", "R1"), "zero points");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, acc, "BONUS", 5, "POSTED", "R2"), "unknown type");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, acc, "EARN", 5, "DONE", "R3"), "unknown status");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, UUID.randomUUID(), "EARN", 5, "POSTED", "R4"), "unknown account");
        assertEquals(1, jdbc.update(insert, acc, "EARN", 5, "POSTED", "R5"));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, acc, "EARN", 7, "POSTED", "R5"), "the same type and reference cannot repeat");
        assertEquals(1, jdbc.update(insert, acc, "ADJUST", 7, "POSTED", "R5"), "but another type may share a reference");
    }

    @Test
    void theDatabaseRefusesBrokenAccountsAndRewards() {
        UUID u = user(); svc.accountId(u);
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("update loyalty_accounts set status = 'CLOSED' where user_id = ?", u));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("update loyalty_accounts set lifetime_points = -1 where user_id = ?", u));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("insert into loyalty_accounts (id, user_id) values (gen_random_uuid(), ?)", u), "one account per user");
        String insert = "insert into loyalty_rewards (name, points_cost, value, valid_days) values ('r', ?, ?, ?)";
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, 0, new BigDecimal("5"), 30), "a reward must cost something");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, 10, BigDecimal.ZERO, 30), "and be worth something");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, 10, new BigDecimal("5"), 0));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, 10, new BigDecimal("5"), 366));
        assertEquals(1, jdbc.update(insert, 10, new BigDecimal("5"), 365));
    }

    @Test
    void aCouponCodeBelongsToExactlyOneRedemption() {
        UUID u = user(); earned(u, "ORD-1", "20000");
        LoyaltyService.Redemption r = svc.redeem(u, reward(100), "key-uniq-001");
        UUID acc = svc.accountId(u);
        UUID tx = jdbc.queryForObject("select transaction_id from loyalty_redemptions where coupon_code = ?", UUID.class, r.couponCode());
        UUID rw = jdbc.queryForObject("select reward_id from loyalty_redemptions where coupon_code = ?", UUID.class, r.couponCode());
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("insert into loyalty_redemptions (account_id, reward_id, transaction_id, points, coupon_code) values (?,?,?,?,?)", acc, rw, tx, 100, r.couponCode()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("delete from loyalty_transactions where id = ?", tx), "a redemption's transaction cannot be deleted");
    }

    // ---- concurrency helper ----

    @SafeVarargs
    private static List<Object> parallel(int copies, Callable<?>... calls) throws Exception {
        List<Callable<?>> all = new ArrayList<>();
        if (calls.length == 1) for (int i = 0; i < copies; i++) all.add(calls[0]); else all.addAll(Arrays.asList(calls));
        ExecutorService pool = Executors.newFixedThreadPool(all.size()); CountDownLatch go = new CountDownLatch(1); List<Future<Object>> fs = new ArrayList<>();
        for (Callable<?> c : all) fs.add(pool.submit(() -> { go.await(); try { return c.call(); } catch (Throwable t) { return t; } }));
        go.countDown();
        List<Object> out = new ArrayList<>(); for (Future<Object> f : fs) out.add(f.get(60, TimeUnit.SECONDS));
        pool.shutdown(); return out;
    }
}
