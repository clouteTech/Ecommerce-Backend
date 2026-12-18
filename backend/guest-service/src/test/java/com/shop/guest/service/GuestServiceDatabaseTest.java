package com.shop.guest.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.guest.config.AppProps;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Real PostgreSQL for the guest database; Redis is a Mockito mock so both "Redis up" and "Redis down" behaviour can be proven without a cache server. */
@Testcontainers
class GuestServiceDatabaseTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static JdbcTemplate jdbc;

    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked") ValueOperations<String, String> ops = mock(ValueOperations.class);
    InternalClient authz = mock(InternalClient.class);
    AppProps props = new AppProps("unused-secret-unused-secret-unused-1", 900, "internal-key-0123456789", "http://127.0.0.1:1", 7, 3);
    GuestService svc;

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
    }

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(ops);
        svc = new GuestService(jdbc, redis, props, authz);
    }

    private String newSession() { return (String) svc.create("JUnit-Browser/1.0").get("sessionKey"); }
    private int count(String sql, Object... a) { return jdbc.queryForObject(sql, Integer.class, a); }

    // ---- session creation ----

    @Test
    void createIssuesAnUnguessableKeyAndStoresOnlyAHashOfTheUserAgent() {
        Map<String, Object> r = svc.create("Mozilla/5.0 secret-device");
        String key = (String) r.get("sessionKey");
        assertEquals(32, key.length(), "24 random bytes, URL-safe base64 without padding");
        assertTrue(key.matches("[A-Za-z0-9_-]{32}"));
        String stored = jdbc.queryForObject("select user_agent_hash from guest_sessions where session_key = ?", String.class, key);
        assertEquals(GuestService.sha("Mozilla/5.0 secret-device"), stored);
        assertEquals(64, stored.length());
        assertFalse(stored.contains("Mozilla"));
        assertEquals("ACTIVE", jdbc.queryForObject("select status from guest_sessions where session_key = ?", String.class, key));
    }

    @Test
    void keysAreUniqueAndExpiryFollowsTheConfiguredDays() {
        String a = (String) svc.create(null).get("sessionKey"), b = (String) svc.create(null).get("sessionKey");
        assertNotEquals(a, b);
        Instant expires = (Instant) svc.create(null).get("expiresAt");
        long days = Duration.between(Instant.now(), expires).toDays();
        assertTrue(days == 6 || days == 7, "7 days from now, got " + days);
        assertNull(jdbc.queryForObject("select user_agent_hash from guest_sessions where session_key = ?", String.class, a), "no user agent means nothing stored");
    }

    @Test
    void theSessionKeyIsCachedInRedisWithTheSameLifetime() {
        String k = newSession();
        verify(ops).set("guest:" + k, "1", Duration.ofDays(7));
    }

    @Test
    void aRedisOutageDoesNotStopSessionCreation() {
        doThrow(new RuntimeException("redis down")).when(ops).set(anyString(), anyString(), any(Duration.class));
        String k = (String) svc.create("ua").get("sessionKey");
        assertEquals(1, count("select count(*) from guest_sessions where session_key = ?", k), "the database stays the source of truth");
    }

    // ---- activity ----

    @Test
    void activityIsRecordedAndTouchesLastSeen() {
        String k = newSession();
        jdbc.update("update guest_sessions set last_seen_at = now() - interval '1 day' where session_key = ?", k);
        svc.log(k, "SEARCH", "red mug", null);
        assertEquals(1, count("select count(*) from session_activity_logs l join guest_sessions s on s.id = l.session_id where s.session_key = ? and l.activity_type = 'SEARCH' and l.reference = 'red mug'", k));
        assertTrue(jdbc.queryForObject("select last_seen_at > now() - interval '1 minute' from guest_sessions where session_key = ?", Boolean.class, k));
    }

    @Test
    void longReferenceAndDetailAreTruncatedInsteadOfFailing() {
        String k = newSession();
        svc.log(k, "PRODUCT_VIEW", "r".repeat(500), "d".repeat(500));
        Map<String, Object> row = jdbc.queryForMap("select reference, detail from session_activity_logs l join guest_sessions s on s.id = l.session_id where s.session_key = ?", k);
        assertEquals(120, ((String) row.get("reference")).length());
        assertEquals(200, ((String) row.get("detail")).length());
    }

    @Test
    void aRunawayClientCannotFillTheActivityTable() {
        String k = newSession();
        for (int i = 0; i < 10; i++) svc.log(k, "PAGE_VIEW", "/p" + i, null);
        assertEquals(3, count("select count(*) from session_activity_logs l join guest_sessions s on s.id = l.session_id where s.session_key = ?", k), "capped at maxActivitiesPerSession");
    }

    @Test
    void unknownSessionKeysAreRejected() {
        ApiException e = assertThrows(ApiException.class, () -> svc.log("does-not-exist", "PAGE_VIEW", "/", null));
        assertEquals(HttpStatus.NOT_FOUND, e.status());
        assertEquals("SESSION_NOT_FOUND", e.code());
    }

    @Test
    void anExpiredSessionIsRejectedWhenRedisHasNoEntry() {
        String k = newSession();
        jdbc.update("update guest_sessions set expires_at = now() - interval '1 minute' where session_key = ?", k);
        when(redis.hasKey("guest:" + k)).thenReturn(false);
        assertEquals("SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> svc.log(k, "PAGE_VIEW", "/", null)).code());
    }

    @Test
    void aRedisHitSkipsTheExpiryCheckButNeverRevivesAConvertedSession() {
        String k = newSession();
        when(redis.hasKey("guest:" + k)).thenReturn(true);
        assertDoesNotThrow(() -> svc.log(k, "PAGE_VIEW", "/", null));
        jdbc.update("update guest_sessions set status = 'CONVERTED' where session_key = ?", k);
        assertEquals("SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> svc.log(k, "PAGE_VIEW", "/", null)).code(), "a converted session no longer accepts guest activity even if the cache still has it");
    }

    @Test
    void whenRedisFailsTheDatabaseDecides() {
        String k = newSession();
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("redis down"));
        assertDoesNotThrow(() -> svc.log(k, "CATEGORY_VIEW", "shoes", null));
        assertEquals("SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> svc.log("unknown-while-redis-down", "PAGE_VIEW", "/", null)).code());
    }

    @Test
    void theDatabaseRefusesAnInvalidActivityType() {
        String k = newSession();
        assertThrows(DataIntegrityViolationException.class, () -> svc.log(k, "HACK", "x", null));
    }

    // ---- conversion ----

    @Test
    void signingInConvertsTheSessionOnceAndAnnouncesIt() {
        String k = newSession();
        AuthUser customer = new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
        int events = count("select count(*) from outbox_events where event_type = 'GuestConverted'");
        svc.convert(customer, k);
        svc.convert(customer, k);
        Map<String, Object> row = jdbc.queryForMap("select status, converted_user_id from guest_sessions where session_key = ?", k);
        assertEquals("CONVERTED", row.get("status"));
        assertEquals(customer.userId(), row.get("converted_user_id"));
        assertEquals(events + 1, count("select count(*) from outbox_events where event_type = 'GuestConverted'"), "one event only, however many times it is called");
        verify(redis, times(1)).delete("guest:" + k);
    }

    @Test
    void anotherUserCannotTakeOverAnAlreadyConvertedSession() {
        String k = newSession();
        AuthUser first = new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER")), second = new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
        svc.convert(first, k);
        svc.convert(second, k);
        assertEquals(first.userId(), jdbc.queryForObject("select converted_user_id from guest_sessions where session_key = ?", UUID.class, k));
    }

    @Test
    void convertingAnUnknownKeyChangesNothing() {
        int events = count("select count(*) from outbox_events");
        svc.convert(new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER")), "no-such-key");
        assertEquals(events, count("select count(*) from outbox_events"));
    }

    @Test
    void conversionSurvivesARedisFailure() {
        String k = newSession();
        when(redis.delete(anyString())).thenThrow(new RuntimeException("redis down"));
        svc.convert(new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER")), k);
        assertEquals("CONVERTED", jdbc.queryForObject("select status from guest_sessions where session_key = ?", String.class, k));
    }

    // ---- expiry ----

    @Test
    void theHourlyJobExpiresOnlyOverdueActiveSessions() {
        String overdue = newSession(), fresh = newSession(), converted = newSession();
        jdbc.update("update guest_sessions set expires_at = now() - interval '1 hour' where session_key in (?, ?)", overdue, converted);
        jdbc.update("update guest_sessions set status = 'CONVERTED' where session_key = ?", converted);
        svc.expire();
        assertEquals("EXPIRED", jdbc.queryForObject("select status from guest_sessions where session_key = ?", String.class, overdue));
        assertEquals("ACTIVE", jdbc.queryForObject("select status from guest_sessions where session_key = ?", String.class, fresh));
        assertEquals("CONVERTED", jdbc.queryForObject("select status from guest_sessions where session_key = ?", String.class, converted));
    }

    // ---- stats ----

    private final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @Test
    void statsRequireTheViewReportsPermissionAndFailClosed() {
        when(authz.post(anyString(), any(), eq(GuestService.Decision.class))).thenReturn(new GuestService.Decision(false, "no", "p"));
        assertEquals("PERMISSION_DENIED", assertThrows(ApiException.class, () -> svc.stats(admin)).code());
        when(authz.post(anyString(), any(), eq(GuestService.Decision.class))).thenReturn(null);
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class, () -> svc.stats(admin)).status());
    }

    @Test
    void statsCountSessionsConversionsAndTopSearches() {
        when(authz.post(anyString(), any(), eq(GuestService.Decision.class))).thenReturn(new GuestService.Decision(true, "ok", "p"));
        String k = newSession();
        for (int i = 0; i < 2; i++) { svc.log(k, "SEARCH", "stats-term-xyz", null); }
        long before = ((Number) svc.stats(admin).get("converted")).longValue();
        svc.convert(new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER")), newSession());
        Map<String, Object> s = svc.stats(admin);
        assertEquals(before + 1, ((Number) s.get("converted")).longValue());
        assertTrue(((Number) s.get("total")).longValue() >= 2);
        assertTrue(((Number) s.get("sessionsToday")).longValue() >= 2);
        assertTrue(((List<?>) s.get("topSearches")).stream().anyMatch(m -> "stats-term-xyz".equals(((Map<?, ?>) m).get("term"))));
        assertTrue(((List<?>) s.get("topSearches")).size() <= 8);
    }

    // ---- helpers ----

    @Test
    void shaIsDeterministicLowercaseHexOf64Characters() {
        assertEquals(GuestService.sha("abc"), GuestService.sha("abc"));
        assertNotEquals(GuestService.sha("abc"), GuestService.sha("abd"));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", GuestService.sha("abc"));
        assertEquals("abcde", GuestService.trunc("abcdefgh", 5));
        assertEquals("abc", GuestService.trunc("abc", 5));
        assertNull(GuestService.trunc(null, 5));
        assertEquals("guest:K", svc.key("K"));
        assertDoesNotThrow(() -> Timestamp.from(Instant.now()));
    }
}
