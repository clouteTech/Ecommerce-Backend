package com.shop.customer.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.customer.domain.Entities.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/**
 * Consents: privacy policy, terms and marketing. Each has versioned text; the customer's current choice is one row per type, every change is
 * appended to the history with a hash of the caller's address. Terms and privacy are mandatory (they can only end with the account);
 * marketing is optional and can be withdrawn at any time. Publishing a new version of a mandatory document requires customers to accept it again.
 */
@Service
public class ConsentService {
    static final Set<String> TYPES = Set.of("PRIVACY", "TERMS", "MARKETING");
    static final Set<String> SOURCES = Set.of("REGISTRATION", "PROFILE", "CHECKOUT");
    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final CustomerService customers; private final ObjectMapper json;

    public ConsentService(JdbcTemplate jdbc, TransactionTemplate tx, CustomerService customers, ObjectMapper json) { this.jdbc = jdbc; this.tx = tx; this.customers = customers; this.json = json; }

    public record Document(UUID id, String consentType, String version, String title, String content, boolean mandatory, String status, String publishedBy, Instant publishedAt) {}
    public record Mine(String consentType, String title, String content, boolean mandatory, String currentVersion, String acceptedVersion, String status, boolean accepted, boolean actionRequired, Instant grantedAt, Instant withdrawnAt) {}
    public record Entry(UUID id, String consentType, String version, String action, String source, Instant createdAt) {}
    public record Status(boolean termsAccepted, boolean privacyAccepted, boolean marketingGranted) {}

    private static final org.springframework.jdbc.core.RowMapper<Document> DOC = (r, i) -> new Document(r.getObject("id", UUID.class), r.getString("consent_type"), r.getString("version"), r.getString("title"), r.getString("content"), r.getBoolean("mandatory"), r.getString("status"), r.getString("published_by"), r.getTimestamp("published_at").toInstant());

    static String hash(String ip) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((ip == null ? "" : ip).getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private void outbox(UUID aggregate, String type, Map<String, Object> payload) {
        try { jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", aggregate, type, json.writeValueAsString(payload)); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
    private Document active(String type) { return jdbc.query("select * from consent_documents where consent_type = ? and status = 'ACTIVE'", DOC, type).stream().findFirst().orElseThrow(() -> ApiException.notFound("CONSENT_DOCUMENT_NOT_FOUND", "No active document for " + type)); }
    private static String type(String t) { String x = t == null ? "" : t.trim().toUpperCase(); if (!TYPES.contains(x)) throw ApiException.badRequest("CONSENT_TYPE", "Unknown consent type"); return x; }

    // ---- customer ----
    public List<Mine> mine(AuthUser u) {
        UUID cid = customers.me(u).getId(); List<Mine> out = new ArrayList<>();
        for (Document d : jdbc.query("select * from consent_documents where status = 'ACTIVE' order by consent_type", DOC)) {
            Map<String, Object> c = jdbc.queryForList("select * from customer_consents where customer_id = ? and consent_type = ?", cid, d.consentType()).stream().findFirst().orElse(null);
            String status = c == null ? "NONE" : (String) c.get("status"), accepted = c == null ? null : (String) c.get("version");
            boolean ok = "GRANTED".equals(status) && d.version().equals(accepted);
            out.add(new Mine(d.consentType(), d.title(), d.content(), d.mandatory(), d.version(), accepted, status, "GRANTED".equals(status), d.mandatory() && !ok,
                    c == null || c.get("granted_at") == null ? null : ((java.sql.Timestamp) c.get("granted_at")).toInstant(), c == null || c.get("withdrawn_at") == null ? null : ((java.sql.Timestamp) c.get("withdrawn_at")).toInstant()));
        }
        return out;
    }

    /** Grant (accept the current version) or withdraw. Granting an out-of-date version is refused; mandatory consents cannot be withdrawn. */
    public Mine change(AuthUser u, String typeIn, String version, boolean granted, String source, String ip) {
        String t = type(typeIn); String src = source == null ? "PROFILE" : source.toUpperCase();
        if (!SOURCES.contains(src)) throw ApiException.badRequest("CONSENT_SOURCE", "Unknown source");
        Document d = active(t); UUID cid = customers.me(u).getId(); String who = u.userId().toString();
        if (granted) {
            if (!d.version().equals(version)) throw ApiException.conflict("CONSENT_VERSION_OUTDATED", "This text was updated. Please read and accept version " + d.version() + ".");
        } else if (d.mandatory()) throw ApiException.conflict("CONSENT_MANDATORY", "The " + d.title().toLowerCase() + " is required to use your account. To withdraw it, close your account.");
        Map<String, Object> cur = jdbc.queryForList("select * from customer_consents where customer_id = ? and consent_type = ?", cid, t).stream().findFirst().orElse(null);
        boolean unchanged = cur != null && ((granted && "GRANTED".equals(cur.get("status")) && d.version().equals(cur.get("version"))) || (!granted && "WITHDRAWN".equals(cur.get("status"))));
        if (!unchanged) {
            String action = granted ? "GRANTED" : "WITHDRAWN"; String ver = granted ? d.version() : (cur == null ? d.version() : (String) cur.get("version"));
            try {
                tx.executeWithoutResult(s -> {
                    if (cur == null) jdbc.update("insert into customer_consents (customer_id, consent_type, version, status, granted_at, withdrawn_at) values (?,?,?,?,?,?)", cid, t, ver, action, granted ? java.sql.Timestamp.from(Instant.now()) : null, granted ? null : java.sql.Timestamp.from(Instant.now()));
                    else if (granted) jdbc.update("update customer_consents set version = ?, status = 'GRANTED', granted_at = now(), withdrawn_at = null, updated_at = now() where customer_id = ? and consent_type = ?", ver, cid, t);
                    else jdbc.update("update customer_consents set status = 'WITHDRAWN', withdrawn_at = now(), updated_at = now() where customer_id = ? and consent_type = ?", cid, t);
                    jdbc.update("insert into consent_history (customer_id, consent_type, version, action, source, ip_hash) values (?,?,?,?,?,?)", cid, t, ver, action, src, hash(ip));
                    Map<String, Object> p = new LinkedHashMap<>(); p.put("userId", who); p.put("customerId", cid); p.put("consentType", t); p.put("version", ver); p.put("source", src);
                    outbox(cid, granted ? "ConsentGranted" : "ConsentWithdrawn", p);
                });
            } catch (DuplicateKeyException e) { /* a parallel identical request created the row first */ }
        }
        return mine(u).stream().filter(m -> m.consentType().equals(t)).findFirst().orElseThrow();
    }

    public List<Entry> history(AuthUser u) { return entries(customers.me(u).getId()); }
    private List<Entry> entries(UUID cid) { return jdbc.query("select * from consent_history where customer_id = ? order by created_at desc limit 200", (r, i) -> new Entry(r.getObject("id", UUID.class), r.getString("consent_type"), r.getString("version"), r.getString("action"), r.getString("source"), r.getTimestamp("created_at").toInstant()), cid); }

    // ---- internal ----
    /** Used by checkout. A user without a profile has accepted nothing. */
    public Status statusOfUser(UUID userId) {
        List<UUID> p = jdbc.query("select id from customer_profiles where user_id = ?", (r, i) -> r.getObject(1, UUID.class), userId);
        if (p.isEmpty()) return new Status(false, false, false);
        boolean terms = ok(p.get(0), "TERMS"), privacy = ok(p.get(0), "PRIVACY"), marketing = jdbc.queryForObject("select count(*) from customer_consents where customer_id = ? and consent_type = 'MARKETING' and status = 'GRANTED'", Integer.class, p.get(0)) > 0;
        return new Status(terms, privacy, marketing);
    }
    private boolean ok(UUID cid, String type) { return jdbc.queryForObject("select count(*) from customer_consents c join consent_documents d on d.consent_type = c.consent_type and d.status = 'ACTIVE' where c.customer_id = ? and c.consent_type = ? and c.status = 'GRANTED' and c.version = d.version", Integer.class, cid, type) > 0; }

    // ---- admin ----
    public List<Document> documents(AuthUser u) { customers.require(u, "MANAGE_PLATFORM_CONFIG", Map.of()); return jdbc.query("select * from consent_documents order by consent_type, published_at desc", DOC); }

    /** Publishes a new version; the previous one is retired. Customers must accept a new mandatory version again. */
    public Document publish(AuthUser u, String typeIn, String version, String title, String content) {
        customers.require(u, "MANAGE_PLATFORM_CONFIG", Map.of()); String t = type(typeIn); boolean mandatory = !"MARKETING".equals(t);
        if (jdbc.queryForObject("select count(*) from consent_documents where consent_type = ? and version = ?", Integer.class, t, version) > 0) throw ApiException.conflict("VERSION_EXISTS", "Version " + version + " of this document already exists");
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            jdbc.update("update consent_documents set status = 'RETIRED' where consent_type = ? and status = 'ACTIVE'", t);
            jdbc.update("insert into consent_documents (id, consent_type, version, title, content, mandatory, published_by) values (?,?,?,?,?,?,?)", id, t, version, title.trim(), content.trim(), mandatory, u.userId().toString());
            outbox(id, "ConsentDocumentPublished", new LinkedHashMap<>(Map.of("consentType", t, "version", version, "publishedBy", u.userId().toString())));
        });
        return jdbc.queryForObject("select * from consent_documents where id = ?", DOC, id);
    }

    public Map<String, Object> ofCustomer(AuthUser u, UUID profileId) {
        customers.require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER"));
        List<Map<String, Object>> cur = jdbc.queryForList("select consent_type as \"consentType\", version, status, granted_at as \"grantedAt\", withdrawn_at as \"withdrawnAt\" from customer_consents where customer_id = ? order by consent_type", profileId);
        return Map.of("current", cur, "history", entries(profileId));
    }

    public Map<String, Object> stats(AuthUser u) {
        customers.require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER"));
        return Map.of("byType", jdbc.queryForList("select consent_type as \"consentType\", sum((status = 'GRANTED')::int) as granted, sum((status = 'WITHDRAWN')::int) as withdrawn from customer_consents group by consent_type order by 1"),
                "customers", jdbc.queryForObject("select count(*) from customer_profiles", Long.class));
    }
}
