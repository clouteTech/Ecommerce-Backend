package com.shop.audit.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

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

/** Real PostgreSQL + the real migration: append-only guarantees, idempotent event recording, filtering, paging and the permission gate. */
@Testcontainers
class AuditServiceDatabaseTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static final ObjectMapper JSON = new ObjectMapper();
    static JdbcTemplate jdbc;

    InternalClient authz = mock(InternalClient.class), identity = mock(InternalClient.class);
    AuditService svc;
    final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
    }

    @BeforeEach
    void allow() {
        svc = new AuditService(jdbc, JSON, authz, identity, "");
        when(authz.post(anyString(), any(), eq(AuditService.Decision.class))).thenReturn(new AuditService.Decision(true, "ok", "p"));
    }

    private EventEnvelope event(String type, String source, String aggregate, String data) throws Exception {
        return new EventEnvelope(UUID.randomUUID(), type, 1, Instant.now(), source, aggregate, JSON.readTree(data));
    }

    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }

    @Test
    void everyEventIsStoredWithAReadableSummaryAndTheActor() throws Exception {
        UUID user = UUID.randomUUID();
        EventEnvelope e = event("OrderCreated", "order-service", UUID.randomUUID().toString(), "{\"orderNumber\":\"ORD-77\",\"total\":\"250.00\",\"userId\":\"" + user + "\"}");
        svc.record(e);
        Map<String, Object> row = jdbc.queryForMap("select * from audit_logs where event_id = ?", e.eventId());
        assertEquals("Order Created orderNumber=ORD-77 total=250.00", row.get("summary"));
        assertEquals(user.toString(), row.get("actor_id"));
        assertEquals("order-service", row.get("source_service"));
    }

    @Test
    void changedByWinsOverUserIdAsTheActor() throws Exception {
        EventEnvelope e = event("SellerStatusChanged", "seller-service", UUID.randomUUID().toString(), "{\"changedBy\":\"admin-1\",\"userId\":\"someone-else\",\"status\":\"ACTIVE\"}");
        svc.record(e);
        assertEquals("admin-1", jdbc.queryForObject("select actor_id from audit_logs where event_id = ?", String.class, e.eventId()));
    }

    @Test
    void aReplayedEventIsStoredOnceAndDoesNotDuplicateTheAdminLog() throws Exception {
        EventEnvelope e = event("ProductApproved", "catalog-service", UUID.randomUUID().toString(), "{\"changedBy\":\"admin-replay\",\"sku\":\"SKU-1\"}");
        svc.record(e);
        svc.record(e);
        svc.record(e);
        assertEquals(1, count("select count(*) from audit_logs where event_id = ?", e.eventId()));
        assertEquals(1, count("select count(*) from admin_activity_logs where admin_user_id = 'admin-replay'"));
    }

    @Test
    void adminDecisionsAlsoGoToTheAdminActivityLogWhileOrdinaryEventsDoNot() throws Exception {
        svc.record(event("ReturnApproved", "returns-service", UUID.randomUUID().toString(), "{\"changedBy\":\"admin-ret\"}"));
        svc.record(event("OrderCreated", "order-service", UUID.randomUUID().toString(), "{\"userId\":\"customer-x\"}"));
        assertEquals(1, count("select count(*) from admin_activity_logs where admin_user_id = 'admin-ret' and action = 'ReturnApproved'"));
        assertEquals(0, count("select count(*) from admin_activity_logs where admin_user_id = 'customer-x'"));
    }

    @Test
    void adminActionWithoutAnActorIsAttributedToTheSourceService() throws Exception {
        svc.record(event("PayoutCompleted", "settlement-service", UUID.randomUUID().toString(), "{\"amount\":\"10.00\"}"));
        assertEquals(1, count("select count(*) from admin_activity_logs where admin_user_id = 'settlement-service' and action = 'PayoutCompleted'"));
    }

    @Test
    void configurationChangesAreLoggedWithOldAndNewValues() throws Exception {
        EventEnvelope e = event("ConfigChanged", "platform-config-service", UUID.randomUUID().toString(),
                "{\"key\":\"tax.gst_percent\",\"oldValue\":\"18\",\"newValue\":\"12\",\"changedBy\":\"super-1\"}");
        svc.record(e);
        Map<String, Object> row = jdbc.queryForMap("select * from configuration_change_logs where event_id = ?", e.eventId());
        assertEquals("tax.gst_percent", row.get("config_key"));
        assertEquals("18", row.get("old_value"));
        assertEquals("12", row.get("new_value"));
        assertEquals("super-1", row.get("changed_by"));
    }

    @Test
    void configurationChangeWithoutAnActorIsRecordedAsUnknownAndNullValuesStayNull() throws Exception {
        EventEnvelope e = event("ConfigChanged", "platform-config-service", UUID.randomUUID().toString(), "{\"key\":\"feature.x\"}");
        svc.record(e);
        Map<String, Object> row = jdbc.queryForMap("select * from configuration_change_logs where event_id = ?", e.eventId());
        assertEquals("unknown", row.get("changed_by"));
        assertNull(row.get("old_value"));
        assertNull(row.get("new_value"));
    }

    @Test
    void summaryIsCappedAt300Characters() throws Exception {
        String longTitle = "x".repeat(500);
        EventEnvelope e = event("TicketUpdated", "support-service", UUID.randomUUID().toString(), "{\"title\":\"" + longTitle + "\"}");
        svc.record(e);
        assertEquals(300, jdbc.queryForObject("select length(summary) from audit_logs where event_id = ?", Integer.class, e.eventId()));
    }

    // ---- append-only ----

    @Test
    void auditRowsCannotBeUpdatedOrDeletedEvenWithDirectSql() throws Exception {
        EventEnvelope e = event("OrderCreated", "order-service", UUID.randomUUID().toString(), "{}");
        svc.record(e);
        DataAccessException upd = assertThrows(DataAccessException.class, () -> jdbc.update("update audit_logs set summary = 'tampered' where event_id = ?", e.eventId()));
        assertTrue(upd.getMessage().contains("audit records cannot be changed or deleted"));
        assertThrows(DataAccessException.class, () -> jdbc.update("delete from audit_logs where event_id = ?", e.eventId()));
        assertThrows(DataAccessException.class, () -> jdbc.update("delete from admin_activity_logs"));
        assertThrows(DataAccessException.class, () -> jdbc.update("update security_audit_logs set severity = 'INFO'"));
        assertThrows(DataAccessException.class, () -> jdbc.update("delete from configuration_change_logs"));
        assertEquals(1, count("select count(*) from audit_logs where event_id = ?", e.eventId()));
    }

    // ---- reads ----

    @Test
    void logsCanBeFilteredBySourceTypeAndFreeText() throws Exception {
        String agg = UUID.randomUUID().toString();
        svc.record(event("ZetaThing", "zeta-service", agg, "{\"orderNumber\":\"ORD-ZETA-1\"}"));
        svc.record(event("ZetaOther", "zeta-service", UUID.randomUUID().toString(), "{}"));
        svc.record(event("AlphaThing", "alpha-service", UUID.randomUUID().toString(), "{\"orderNumber\":\"ORD-ZETA-1\"}"));

        assertEquals(2, svc.logs(admin, null, null, "ORD-ZETA-1", null, null, 0, 20).total(), "summary search matches two rows (one on each service)");
        assertEquals(2, svc.logs(admin, "zeta-service", null, null, null, null, 0, 20).total());
        assertEquals(1, svc.logs(admin, "zeta-service", "ZetaThing", null, null, null, 0, 20).total());
        assertEquals(1, svc.logs(admin, null, null, agg, null, null, 0, 20).total(), "an exact aggregate id also matches");
        assertEquals(0, svc.logs(admin, "no-such-service", null, null, null, null, 0, 20).total());
    }

    @Test
    void searchTextIsTreatedAsDataNotSql() {
        AuditService.PageResult r = svc.logs(admin, null, null, "'; drop table audit_logs; --", null, null, 0, 20);
        assertEquals(0, r.total());
        assertTrue(count("select count(*) from information_schema.tables where table_name = 'audit_logs'") == 1);
    }

    @Test
    void dateFiltersAreInclusiveOfFromAndExclusiveOfTo() throws Exception {
        jdbc.execute("alter table audit_logs disable trigger trg_audit_immutable");
        try {
            jdbc.update("insert into audit_logs (event_id, event_type, source_service, aggregate_id, summary, payload, occurred_at) values (?, 'DateProbe', 'date-service', 'a', 's', '{}'::jsonb, timestamptz '2020-01-01 00:00:00+00')", UUID.randomUUID());
            jdbc.update("insert into audit_logs (event_id, event_type, source_service, aggregate_id, summary, payload, occurred_at) values (?, 'DateProbe', 'date-service', 'a', 's', '{}'::jsonb, timestamptz '2020-01-02 00:00:00+00')", UUID.randomUUID());
        } finally { jdbc.execute("alter table audit_logs enable trigger trg_audit_immutable"); }
        assertEquals(2, svc.logs(admin, "date-service", null, null, "2020-01-01T00:00:00Z", "2020-01-03T00:00:00Z", 0, 20).total());
        assertEquals(1, svc.logs(admin, "date-service", null, null, "2020-01-01T00:00:00Z", "2020-01-02T00:00:00Z", 0, 20).total(), "'to' is exclusive");
        assertEquals(1, svc.logs(admin, "date-service", null, null, "2020-01-02T00:00:00Z", null, 0, 20).total(), "'from' is inclusive");
    }

    @Test
    void malformedDatesAreAClientErrorNotAServerError() {
        ApiException e = assertThrows(ApiException.class, () -> svc.logs(admin, null, null, null, "yesterday", null, 0, 20));
        assertEquals(HttpStatus.BAD_REQUEST, e.status());
        assertEquals("DATE_INVALID", e.code());
        assertEquals("DATE_INVALID", assertThrows(ApiException.class, () -> svc.logs(admin, null, null, null, null, "2020-13-45", 0, 20)).code());
    }

    @Test
    void pagingSizeIsClampedAndPagesAreCounted() throws Exception {
        for (int i = 0; i < 25; i++) svc.record(event("PageProbe", "page-service", UUID.randomUUID().toString(), "{}"));
        AuditService.PageResult p0 = svc.logs(admin, "page-service", null, null, null, null, 0, 10);
        assertEquals(10, p0.items().size());
        assertEquals(25, p0.total());
        assertEquals(3, p0.totalPages());
        assertEquals(5, svc.logs(admin, "page-service", null, null, null, null, 2, 10).items().size(), "the last page holds the remainder");
        assertEquals(0, svc.logs(admin, "page-service", null, null, null, null, 9, 10).items().size(), "a page past the end is empty, not an error");
        assertEquals(1, svc.logs(admin, "page-service", null, null, null, null, 0, 0).size(), "size 0 is raised to 1");
        assertEquals(100, svc.logs(admin, "page-service", null, null, null, null, 0, 5000).size(), "size is capped at 100");
        assertEquals(0, svc.logs(admin, "page-service", null, null, null, null, -5, 10).page(), "a negative page becomes page 0");
    }

    @Test
    void newestLogsComeFirst() throws Exception {
        svc.record(event("OrderTest", "order-probe", "a1", "{}"));
        Thread.sleep(15);
        svc.record(event("OrderTest", "order-probe", "a2", "{}"));
        List<Map<String, Object>> items = svc.logs(admin, "order-probe", null, null, null, null, 0, 10).items();
        assertEquals("a2", items.get(0).get("aggregate_id"));
    }

    @Test
    void adminActivityAndConfigChangesAndStatsAreReadable() throws Exception {
        svc.record(event("AdminInvited", "admin-service", UUID.randomUUID().toString(), "{\"changedBy\":\"super-stat\"}"));
        assertEquals(1, svc.adminActivity(admin, "super-stat", 0, 20).total());
        assertEquals(0, svc.adminActivity(admin, "nobody", 0, 20).total());
        assertTrue(svc.adminActivity(admin, "", 0, 20).total() >= 1, "a blank filter means everyone");
        assertTrue(svc.configChanges(admin, 0, 20).total() >= 0);
        Map<String, Object> stats = svc.stats(admin);
        assertTrue(((Number) stats.get("total")).longValue() >= 1);
        assertTrue(((List<?>) stats.get("bySource")).size() >= 1);
        assertTrue(((List<?>) stats.get("topTypes")).size() <= 8);
    }

    // ---- security events pulled from identity ----

    @Test
    void securityEventsArePulledOnceAndTheCursorMovesForward() {
        UUID id1 = UUID.randomUUID(), id2 = UUID.randomUUID(), user = UUID.randomUUID();
        Instant t1 = Instant.now().minusSeconds(120), t2 = Instant.now().minusSeconds(60);
        when(identity.get(anyString(), eq(AuditService.SecEvent[].class))).thenReturn(new AuditService.SecEvent[]{
                new AuditService.SecEvent(id1, user, "LOGIN_FAILED", "WARN", t1), new AuditService.SecEvent(id2, null, "PASSWORD_CHANGED", null, t2)});
        svc.pullSecurityEvents();
        svc.pullSecurityEvents();
        assertEquals(2, count("select count(*) from security_audit_logs where source_event_id in (?, ?)", id1, id2));
        assertEquals("INFO", jdbc.queryForObject("select severity from security_audit_logs where source_event_id = ?", String.class, id2), "a missing severity defaults to INFO");
        assertNull(jdbc.queryForObject("select user_id from security_audit_logs where source_event_id = ?", String.class, id2));
        Instant cursor = jdbc.queryForObject("select position from audit_cursors where name = 'identity-security-events'", java.sql.Timestamp.class).toInstant();
        assertEquals(t2.toEpochMilli(), cursor.toEpochMilli());
        assertTrue(svc.security(admin, "WARN", 0, 20).total() >= 1);
        assertTrue(((Number) svc.stats(admin).get("securityWarnings")).longValue() >= 1);
    }

    @Test
    void anEmptyOrFailingIdentityFeedLeavesTheCursorAlone() {
        Instant before = jdbc.queryForObject("select position from audit_cursors where name = 'identity-security-events'", java.sql.Timestamp.class).toInstant();
        when(identity.get(anyString(), eq(AuditService.SecEvent[].class))).thenReturn(new AuditService.SecEvent[0]);
        svc.pullSecurityEvents();
        when(identity.get(anyString(), eq(AuditService.SecEvent[].class))).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "down"));
        assertDoesNotThrow(svc::pullSecurityEvents);
        Instant after = jdbc.queryForObject("select position from audit_cursors where name = 'identity-security-events'", java.sql.Timestamp.class).toInstant();
        assertEquals(before, after);
    }

    // ---- permission gate ----

    @Test
    void everyReadIsDeniedWithoutTheViewAuditLogsPermission() {
        when(authz.post(anyString(), any(), eq(AuditService.Decision.class))).thenReturn(new AuditService.Decision(false, "no", "p"));
        for (Runnable call : List.<Runnable>of(() -> svc.logs(admin, null, null, null, null, null, 0, 20), () -> svc.adminActivity(admin, null, 0, 20),
                () -> svc.security(admin, null, 0, 20), () -> svc.configChanges(admin, 0, 20), () -> svc.stats(admin))) {
            ApiException e = assertThrows(ApiException.class, call::run);
            assertEquals(HttpStatus.FORBIDDEN, e.status());
            assertEquals("PERMISSION_DENIED", e.code());
        }
    }

    @Test
    void theAuthorizationServiceIsAskedForTheRightPermission() {
        svc.stats(admin);
        org.mockito.Mockito.verify(authz).post(eq("/api/internal/authz/check"),
                org.mockito.ArgumentMatchers.argThat(b -> b instanceof Map<?, ?> m && "VIEW_AUDIT_LOGS".equals(m.get("permission")) && admin.userId().equals(m.get("userId"))),
                eq(AuditService.Decision.class));
    }
}
