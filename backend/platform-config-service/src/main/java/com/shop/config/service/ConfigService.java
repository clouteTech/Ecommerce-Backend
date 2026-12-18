package com.shop.config.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/** Platform configuration with an approval workflow for sensitive values. Every applied change emits ConfigChanged (audit trail + live consumers). */
@Service
public class ConfigService {
    private final JdbcTemplate jdbc; private final InternalClient authz;
    public ConfigService(JdbcTemplate jdbc, @Qualifier("authzClient") InternalClient authz) { this.jdbc = jdbc; this.authz = authz; }

    record Decision(boolean allowed, String reason, String policy) {}
    void require(AuthUser u) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "MANAGE_PLATFORM_CONFIG", "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_PLATFORM_CONFIG permission");
    }
    static String json(String s) { return s == null ? "null" : "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }
    void emit(String type, UUID id, String key, String oldV, String newV, String by) {
        jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, type, "{\"key\":" + json(key) + ",\"oldValue\":" + json(oldV) + ",\"newValue\":" + json(newV) + ",\"changedBy\":" + json(by) + "}");
    }
    static void validate(String type, String v, BigDecimal min, BigDecimal max) {
        if (v == null || v.length() > 500) throw ApiException.badRequest("INVALID_VALUE", "Value is required (max 500 characters)");
        switch (type) {
            case "NUMBER" -> { BigDecimal n; try { n = new BigDecimal(v.trim()); } catch (NumberFormatException e) { throw ApiException.badRequest("INVALID_VALUE", "This value must be a number"); }
                if (n.signum() < 0) throw ApiException.badRequest("INVALID_VALUE", "The number cannot be negative"); if (min != null && n.compareTo(min) < 0) throw ApiException.badRequest("OUT_OF_RANGE", "The minimum allowed is " + min.stripTrailingZeros().toPlainString()); if (max != null && n.compareTo(max) > 0) throw ApiException.badRequest("OUT_OF_RANGE", "The maximum allowed is " + max.stripTrailingZeros().toPlainString()); }
            case "BOOLEAN" -> { if (!v.equals("true") && !v.equals("false")) throw ApiException.badRequest("INVALID_VALUE", "This value must be true or false"); }
            default -> { }
        }
    }

    // ---- reads ----
    public List<Map<String, Object>> settings(AuthUser u) { require(u); return jdbc.queryForList("select id, setting_key as \"key\", setting_value as value, value_type as \"valueType\", description, updated_by as \"updatedBy\", updated_at as \"updatedAt\" from platform_settings order by setting_key"); }
    public List<Map<String, Object>> system(AuthUser u) { require(u); return jdbc.queryForList("select id, config_key as \"key\", config_value as value, category, value_type as \"valueType\", requires_approval as \"requiresApproval\", updated_by as \"updatedBy\", updated_at as \"updatedAt\" from system_configurations order by category, config_key"); }
    public List<Map<String, Object>> security(AuthUser u) { require(u); return jdbc.queryForList("select id, config_key as \"key\", config_value as value, value_type as \"valueType\", min_value as min, max_value as max, description, updated_by as \"updatedBy\", updated_at as \"updatedAt\" from security_configurations order by config_key"); }
    public List<Map<String, Object>> flags(AuthUser u) { require(u); return jdbc.queryForList("select id, flag_key as \"key\", description, enabled, rollout_percent as \"rolloutPercent\", updated_by as \"updatedBy\", updated_at as \"updatedAt\" from feature_flags order by flag_key"); }
    public List<Map<String, Object>> requests(AuthUser u, String status) { require(u); return jdbc.queryForList("select id, target_type as \"targetType\", target_key as \"key\", old_value as \"oldValue\", new_value as \"newValue\", status, requested_by as \"requestedBy\", requested_at as \"requestedAt\", decided_by as \"decidedBy\", decided_at as \"decidedAt\", reason from config_change_requests where (? = '' or status = ?) order by requested_at desc limit 100", status == null ? "" : status, status == null ? "" : status); }

    // ---- direct changes ----
    @Transactional
    public Map<String, Object> setSetting(AuthUser u, String key, String value) {
        require(u); Map<String, Object> row = one("select id, setting_value, value_type from platform_settings where setting_key = ?", key, "SETTING_NOT_FOUND");
        validate((String) row.get("value_type"), value, null, null);
        jdbc.update("update platform_settings set setting_value = ?, updated_by = ?, updated_at = now() where setting_key = ?", value.trim(), u.userId().toString(), key);
        emit("ConfigChanged", (UUID) row.get("id"), "setting:" + key, (String) row.get("setting_value"), value.trim(), u.userId().toString());
        return Map.of("key", key, "value", value.trim(), "applied", true);
    }

    @Transactional
    public Map<String, Object> setFlag(AuthUser u, String key, boolean enabled, int percent) {
        require(u); Map<String, Object> row = one("select id, enabled, rollout_percent from feature_flags where flag_key = ?", key, "FLAG_NOT_FOUND");
        if (percent < 0 || percent > 100) throw ApiException.badRequest("OUT_OF_RANGE", "Rollout must be between 0 and 100");
        jdbc.update("update feature_flags set enabled = ?, rollout_percent = ?, updated_by = ?, updated_at = now() where flag_key = ?", enabled, percent, u.userId().toString(), key);
        emit("ConfigChanged", (UUID) row.get("id"), "flag:" + key, row.get("enabled") + "/" + row.get("rollout_percent"), enabled + "/" + percent, u.userId().toString());
        return Map.of("key", key, "enabled", enabled, "rolloutPercent", percent);
    }

    @Transactional
    public Map<String, Object> createFlag(AuthUser u, String key, String description, boolean enabled) {
        require(u); if (jdbc.queryForObject("select count(*) from feature_flags where flag_key = ?", Integer.class, key) > 0) throw ApiException.conflict("FLAG_EXISTS", "A flag with this key already exists");
        UUID id = UUID.randomUUID(); jdbc.update("insert into feature_flags (id, flag_key, description, enabled, updated_by) values (?, ?, ?, ?, ?)", id, key, description, enabled, u.userId().toString());
        emit("ConfigChanged", id, "flag:" + key, null, String.valueOf(enabled), u.userId().toString()); return Map.of("key", key, "enabled", enabled);
    }

    /** System values apply at once unless the key requires approval; security values always go through a request. */
    @Transactional
    public Map<String, Object> changeSystem(AuthUser u, String key, String value, String reason) {
        require(u); Map<String, Object> row = one("select id, config_value, value_type, requires_approval from system_configurations where config_key = ?", key, "CONFIG_NOT_FOUND");
        validate((String) row.get("value_type"), value, null, null);
        if (!(Boolean) row.get("requires_approval")) { jdbc.update("update system_configurations set config_value = ?, updated_by = ?, updated_at = now() where config_key = ?", value.trim(), u.userId().toString(), key); emit("ConfigChanged", (UUID) row.get("id"), key, (String) row.get("config_value"), value.trim(), u.userId().toString()); return Map.of("key", key, "applied", true, "value", value.trim()); }
        return request("SYSTEM", key, (String) row.get("config_value"), value.trim(), u, reason);
    }

    @Transactional
    public Map<String, Object> changeSecurity(AuthUser u, String key, String value, String reason) {
        require(u); Map<String, Object> row = one("select id, config_value, value_type, min_value, max_value from security_configurations where config_key = ?", key, "CONFIG_NOT_FOUND");
        validate((String) row.get("value_type"), value, (BigDecimal) row.get("min_value"), (BigDecimal) row.get("max_value"));
        return request("SECURITY", key, (String) row.get("config_value"), value.trim(), u, reason);
    }

    Map<String, Object> request(String type, String key, String oldV, String newV, AuthUser u, String reason) {
        if (oldV.equals(newV)) throw ApiException.badRequest("NO_CHANGE", "The value is already " + newV);
        if (jdbc.queryForObject("select count(*) from config_change_requests where target_type = ? and target_key = ? and status = 'PENDING'", Integer.class, type, key) > 0) throw ApiException.conflict("REQUEST_PENDING", "A change to this value is already waiting for approval");
        UUID id = UUID.randomUUID(); jdbc.update("insert into config_change_requests (id, target_type, target_key, old_value, new_value, requested_by, reason) values (?, ?, ?, ?, ?, ?, ?)", id, type, key, oldV, newV, u.userId().toString(), reason);
        emit("ConfigChangeRequested", id, key, oldV, newV, u.userId().toString()); return Map.of("key", key, "applied", false, "requestId", id, "message", "Sent for approval by a second administrator");
    }

    @Transactional
    public Map<String, Object> decide(AuthUser u, UUID id, boolean approve, String note) {
        require(u); Map<String, Object> r = one("select * from config_change_requests where id = ?", id, "REQUEST_NOT_FOUND");
        if (!"PENDING".equals(r.get("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This request was already " + String.valueOf(r.get("status")).toLowerCase());
        if (u.userId().toString().equals(r.get("requested_by"))) throw ApiException.forbidden("SELF_APPROVAL", "You cannot approve your own change; another administrator must");
        if (!approve && (note == null || note.trim().length() < 3)) throw ApiException.badRequest("NOTE_REQUIRED", "Please explain the rejection");
        jdbc.update("update config_change_requests set status = ?, decided_by = ?, decided_at = now(), reason = coalesce(?, reason) where id = ?", approve ? "APPROVED" : "REJECTED", u.userId().toString(), note == null || note.isBlank() ? null : note.trim(), id);
        String type = (String) r.get("target_type"), key = (String) r.get("target_key"), val = (String) r.get("new_value");
        if (approve) {
            String table = "SYSTEM".equals(type) ? "system_configurations" : "security_configurations", col = "SYSTEM".equals(type) ? "config_key" : "config_key";
            Map<String, Object> row = one("select id from " + table + " where " + col + " = ?", key, "CONFIG_NOT_FOUND");
            jdbc.update("update " + table + " set config_value = ?, updated_by = ?, updated_at = now() where " + col + " = ?", val, u.userId().toString(), key);
            emit("ConfigChanged", (UUID) row.get("id"), key, (String) r.get("old_value"), val, u.userId().toString());
        }
        emit(approve ? "ConfigChangeApproved" : "ConfigChangeRejected", id, key, (String) r.get("old_value"), val, u.userId().toString());
        return Map.of("id", id, "status", approve ? "APPROVED" : "REJECTED");
    }

    Map<String, Object> one(String sql, Object arg, String code) { List<Map<String, Object>> l = jdbc.queryForList(sql, arg); if (l.isEmpty()) throw ApiException.notFound(code, "Not found"); return l.get(0); }

    // ---- consumers ----
    public Optional<String> value(String key) {
        for (String q : List.of("select config_value from system_configurations where config_key = ?", "select config_value from security_configurations where config_key = ?", "select setting_value from platform_settings where setting_key = ?")) { List<String> l = jdbc.queryForList(q, String.class, key); if (!l.isEmpty()) return Optional.of(l.get(0)); }
        return Optional.empty();
    }
    public Optional<Boolean> flag(String key, String subject) {
        List<Map<String, Object>> l = jdbc.queryForList("select enabled, rollout_percent from feature_flags where flag_key = ?", key); if (l.isEmpty()) return Optional.empty();
        boolean on = (Boolean) l.get(0).get("enabled"); int pct = ((Number) l.get(0).get("rollout_percent")).intValue();
        if (!on || pct <= 0) return Optional.of(false); if (pct >= 100) return Optional.of(true);
        return Optional.of(Math.floorMod((key + "|" + (subject == null ? "" : subject)).hashCode(), 100) < pct);
    }
    public Map<String, Object> publicView(String subject) {
        Map<String, Object> m = new LinkedHashMap<>(); Map<String, String> s = new LinkedHashMap<>(); jdbc.queryForList("select setting_key, setting_value from platform_settings order by 1").forEach(r -> s.put((String) r.get("setting_key"), (String) r.get("setting_value")));
        Map<String, Boolean> f = new LinkedHashMap<>(); jdbc.queryForList("select flag_key from feature_flags order by 1").forEach(r -> f.put((String) r.get("flag_key"), flag((String) r.get("flag_key"), subject).orElse(false)));
        m.put("settings", s); m.put("flags", f); return m;
    }
}