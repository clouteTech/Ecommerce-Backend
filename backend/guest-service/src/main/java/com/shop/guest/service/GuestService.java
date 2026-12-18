package com.shop.guest.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.guest.config.AppProps;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Anonymous visitor sessions: an unguessable key kept in the browser, validated through Redis (TTL) and recorded in guest_db for analytics. */
@Service
public class GuestService {
    private static final SecureRandom RNG = new SecureRandom();
    private final JdbcTemplate jdbc; private final StringRedisTemplate redis; private final AppProps props; private final InternalClient authz;
    public GuestService(JdbcTemplate jdbc, StringRedisTemplate redis, AppProps props, @Qualifier("authzClient") InternalClient authz) { this.jdbc = jdbc; this.redis = redis; this.props = props; this.authz = authz; }
    record Decision(boolean allowed, String reason, String policy) {}

    static String sha(String s) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new IllegalStateException(e); } }
    String key(String k) { return "guest:" + k; }

    public Map<String, Object> create(String userAgent) {
        byte[] b = new byte[24]; RNG.nextBytes(b); String k = Base64.getUrlEncoder().withoutPadding().encodeToString(b); Instant exp = Instant.now().plus(Duration.ofDays(props.sessionTtlDays()));
        jdbc.update("insert into guest_sessions (id, session_key, user_agent_hash, expires_at) values (?, ?, ?, ?)", UUID.randomUUID(), k, userAgent == null ? null : sha(userAgent), Timestamp.from(exp));
        try { redis.opsForValue().set(key(k), "1", Duration.ofDays(props.sessionTtlDays())); } catch (RuntimeException e) { /* DB remains the source of truth */ }
        return Map.of("sessionKey", k, "expiresAt", exp);
    }

    /** Valid = active in the database and (when Redis is reachable) still present in the cache. Redis only speeds this up. */
    UUID active(String k) {
        List<UUID> l = jdbc.query("select id from guest_sessions where session_key = ? and status = 'ACTIVE' and expires_at > now()", (rs, i) -> (UUID) rs.getObject(1), k);
        if (l.isEmpty()) throw ApiException.notFound("SESSION_NOT_FOUND", "This guest session is not active");
        return l.get(0);
    }

    @Transactional
    public void log(String k, String type, String reference, String detail) {
        UUID id;
        try { Boolean ok = redis.hasKey(key(k)); id = Boolean.TRUE.equals(ok) ? sessionId(k) : active(k); } catch (RuntimeException e) { id = active(k); }
        Integer n = jdbc.queryForObject("select count(*) from session_activity_logs where session_id = ?", Integer.class, id);
        if (n != null && n >= props.maxActivitiesPerSession()) return; // a runaway client cannot fill the table
        jdbc.update("insert into session_activity_logs (session_id, activity_type, reference, detail) values (?, ?, ?, ?)", id, type, trunc(reference, 120), trunc(detail, 200));
        jdbc.update("update guest_sessions set last_seen_at = now() where id = ?", id);
    }
    UUID sessionId(String k) { List<UUID> l = jdbc.query("select id from guest_sessions where session_key = ? and status = 'ACTIVE'", (rs, i) -> (UUID) rs.getObject(1), k); if (l.isEmpty()) throw ApiException.notFound("SESSION_NOT_FOUND", "This guest session is not active"); return l.get(0); }
    static String trunc(String s, int n) { return s == null ? null : (s.length() > n ? s.substring(0, n) : s); }

    /** Called after sign-in: the visitor becomes a customer. */
    @Transactional
    public void convert(AuthUser u, String k) {
        int n = jdbc.update("update guest_sessions set status = 'CONVERTED', converted_user_id = ?, last_seen_at = now() where session_key = ? and status = 'ACTIVE'", u.userId(), k);
        if (n == 1) { try { redis.delete(key(k)); } catch (RuntimeException ignored) { } jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, 'GuestConverted', ?::jsonb)", UUID.randomUUID(), "{\"userId\":\"" + u.userId() + "\"}"); }
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 120_000)
    public void expire() { jdbc.update("update guest_sessions set status = 'EXPIRED' where status = 'ACTIVE' and expires_at < now()"); }

    public Map<String, Object> stats(AuthUser u) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "VIEW_REPORTS", "context", Map.of("request.method", "GET")), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the VIEW_REPORTS permission");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sessionsToday", jdbc.queryForObject("select count(*) from guest_sessions where first_seen_at > date_trunc('day', now())", Long.class)); m.put("activeSessions", jdbc.queryForObject("select count(*) from guest_sessions where status = 'ACTIVE' and last_seen_at > now() - interval '30 minutes'", Long.class));
        m.put("converted", jdbc.queryForObject("select count(*) from guest_sessions where status = 'CONVERTED'", Long.class)); m.put("total", jdbc.queryForObject("select count(*) from guest_sessions", Long.class));
        m.put("topSearches", jdbc.queryForList("select reference as term, count(*) as searches from session_activity_logs where activity_type = 'SEARCH' and reference is not null group by 1 order by 2 desc limit 8"));
        m.put("topProducts", jdbc.queryForList("select coalesce(detail, reference) as product, count(*) as views from session_activity_logs where activity_type = 'PRODUCT_VIEW' group by 1 order by 2 desc limit 8"));
        return m;
    }
}