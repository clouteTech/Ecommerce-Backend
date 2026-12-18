package com.shop.audit.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.audit.config.AppProps;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventConsumerRunner;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/**
 * Immutable audit trail. Every Kafka event from every service is stored once (event id is unique), admin/seller decisions also go to the admin activity log,
 * configuration changes to the configuration log, and identity security events are pulled from Identity every 30 s.
 */
@Service
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private static final Set<String> ADMIN_ACTIONS = Set.of("AdminInvited", "AdminActivated", "AdminStatusChanged", "SellerStatusChanged", "ProductApproved", "ProductRejected", "ProductChangesRequested", "ProductUnpublished", "SettlementApproved", "PayoutCompleted", "ReturnApproved", "ReturnRejected", "RefundCompleted", "ConfigChanged", "ConfigChangeApproved");
    private final JdbcTemplate jdbc; private final ObjectMapper json; private final InternalClient authz, identity; private final String bootstrap; private EventConsumerRunner consumer;

    public AuditService(JdbcTemplate jdbc, ObjectMapper json, @Qualifier("authzClient") InternalClient authz, @Qualifier("identityClient") InternalClient identity, @Value("${KAFKA_BOOTSTRAP:}") String bootstrap) { this.jdbc = jdbc; this.json = json; this.authz = authz; this.identity = identity; this.bootstrap = bootstrap; }

    record Decision(boolean allowed, String reason, String policy) {}
    record SecEvent(UUID id, UUID userId, String eventType, String severity, Instant createdAt) {}
    public record PageResult(List<Map<String, Object>> items, int page, int size, long total, int totalPages) {}

    @PostConstruct void start() { consumer = new EventConsumerRunner(bootstrap, "audit-service", json, this::record).start(); }
    @PreDestroy void stop() { if (consumer != null) consumer.close(); }

    static String summary(EventEnvelope e) {
        JsonNode d = e.data(); StringBuilder s = new StringBuilder(e.type().replaceAll("([a-z])([A-Z])", "$1 $2"));
        for (String k : List.of("orderNumber", "title", "status", "sku", "amount", "total", "key")) if (d.hasNonNull(k)) s.append(' ').append(k).append('=').append(d.get(k).asText());
        return s.length() > 300 ? s.substring(0, 300) : s.toString();
    }

    @Transactional
    public void record(EventEnvelope e) {
        String actor = e.data().hasNonNull("changedBy") ? e.data().get("changedBy").asText() : e.data().hasNonNull("userId") ? e.data().get("userId").asText() : null;
        int n = jdbc.update("insert into audit_logs (event_id, event_type, source_service, aggregate_id, actor_id, summary, payload, occurred_at) values (?, ?, ?, ?, ?, ?, ?::jsonb, ?) on conflict (event_id) do nothing", e.eventId(), e.type(), e.source(), e.aggregateId(), actor, summary(e), e.data().toString(), Timestamp.from(e.occurredAt()));
        if (n == 0) return;
        if (ADMIN_ACTIONS.contains(e.type())) jdbc.update("insert into admin_activity_logs (admin_user_id, action, detail) values (?, ?, ?)", actor == null ? e.source() : actor, e.type(), summary(e));
        if ("ConfigChanged".equals(e.type())) jdbc.update("insert into configuration_change_logs (config_key, old_value, new_value, changed_by, event_id) values (?, ?, ?, ?, ?) on conflict (event_id) do nothing", e.data().path("key").asText(), e.data().path("oldValue").asText(null), e.data().path("newValue").asText(null), e.data().path("changedBy").asText("unknown"), e.eventId());
    }

    @Scheduled(initialDelay = 30_000, fixedDelay = 30_000)
    public void pullSecurityEvents() {
        try {
            Timestamp pos = jdbc.queryForObject("select position from audit_cursors where name = 'identity-security-events'", Timestamp.class);
            SecEvent[] evs = identity.get("/api/internal/identity/security-events?since=" + pos.toInstant(), SecEvent[].class);
            if (evs == null || evs.length == 0) return;
            Instant last = pos.toInstant();
            for (SecEvent s : evs) { jdbc.update("insert into security_audit_logs (event_type, created_at, source_event_id, user_id, severity) values (?, ?, ?, ?, ?) on conflict (source_event_id) do nothing", s.eventType(), Timestamp.from(s.createdAt()), s.id(), s.userId() == null ? null : s.userId().toString(), s.severity() == null ? "INFO" : s.severity()); if (s.createdAt().isAfter(last)) last = s.createdAt(); }
            jdbc.update("update audit_cursors set position = ?, updated_at = now() where name = 'identity-security-events'", Timestamp.from(last));
        } catch (RuntimeException e) { log.debug("Security event pull skipped: {}", e.getMessage()); }
    }

    void require(AuthUser u, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", Map.of("request.method", "GET")), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }

    PageResult page(String table, String where, List<Object> args, String order, int page, int size) {
        int s = Math.min(Math.max(size, 1), 100), p = Math.max(page, 0);
        long total = jdbc.queryForObject("select count(*) from " + table + where, Long.class, args.toArray());
        List<Object> a2 = new ArrayList<>(args); a2.add(s); a2.add(p * s);
        List<Map<String, Object>> rows = jdbc.queryForList("select * from " + table + where + " order by " + order + " limit ? offset ?", a2.toArray());
        return new PageResult(rows, p, s, total, (int) Math.ceil(total / (double) s));
    }

    /** A malformed date from the query string is the caller's mistake (400), not a server error. */
    private static Instant instant(String v) {
        try { return Instant.parse(v.trim()); } catch (java.time.format.DateTimeParseException e) { throw ApiException.badRequest("DATE_INVALID", "Dates must look like 2026-12-31T00:00:00Z"); }
    }

    public PageResult logs(AuthUser u, String source, String type, String q, String from, String to, int page, int size) {
        require(u, "VIEW_AUDIT_LOGS"); List<Object> a = new ArrayList<>(); StringBuilder w = new StringBuilder(" where 1=1");
        if (source != null && !source.isBlank()) { w.append(" and source_service = ?"); a.add(source); }
        if (type != null && !type.isBlank()) { w.append(" and event_type = ?"); a.add(type); }
        if (q != null && !q.isBlank()) { w.append(" and (summary ilike ? or aggregate_id = ? or actor_id = ?)"); a.add("%" + q.trim() + "%"); a.add(q.trim()); a.add(q.trim()); }
        if (from != null && !from.isBlank()) { w.append(" and occurred_at >= ?"); a.add(Timestamp.from(instant(from))); }
        if (to != null && !to.isBlank()) { w.append(" and occurred_at < ?"); a.add(Timestamp.from(instant(to))); }
        return page("audit_logs", w.toString(), a, "occurred_at desc", page, size);
    }
    public PageResult adminActivity(AuthUser u, String admin, int page, int size) { require(u, "VIEW_AUDIT_LOGS"); return admin == null || admin.isBlank() ? page("admin_activity_logs", "", List.of(), "created_at desc", page, size) : page("admin_activity_logs", " where admin_user_id = ?", List.of(admin), "created_at desc", page, size); }
    public PageResult security(AuthUser u, String severity, int page, int size) { require(u, "VIEW_AUDIT_LOGS"); return severity == null || severity.isBlank() ? page("security_audit_logs", "", List.of(), "created_at desc", page, size) : page("security_audit_logs", " where severity = ?", List.of(severity), "created_at desc", page, size); }
    public PageResult configChanges(AuthUser u, int page, int size) { require(u, "VIEW_AUDIT_LOGS"); return page("configuration_change_logs", "", List.of(), "created_at desc", page, size); }

    public Map<String, Object> stats(AuthUser u) {
        require(u, "VIEW_AUDIT_LOGS"); Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", jdbc.queryForObject("select count(*) from audit_logs", Long.class)); m.put("last24h", jdbc.queryForObject("select count(*) from audit_logs where occurred_at > now() - interval '24 hours'", Long.class));
        m.put("securityWarnings", jdbc.queryForObject("select count(*) from security_audit_logs where severity <> 'INFO' and created_at > now() - interval '7 days'", Long.class));
        m.put("bySource", jdbc.queryForList("select source_service as source, count(*) as events from audit_logs group by 1 order by 2 desc")); m.put("topTypes", jdbc.queryForList("select event_type as type, count(*) as events from audit_logs group by 1 order by 2 desc limit 8"));
        return m;
    }
}