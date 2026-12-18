package com.shop.common.client;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads live platform configuration from platform-config-service with a 60 s cache. If the config service is unreachable the caller's
 * built-in default is used (and the last good value if there was one), so configuration can never take checkout down.
 */
@Component
public class ConfigLookup {
    private record Entry(String value, long at) {}
    private final InternalClient client; private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();

    public ConfigLookup(@Value("${CONFIG_URL:http://localhost:8118}") String url, @Value("${INTERNAL_API_KEY:}") String key) { this.client = new InternalClient("Configuration service", url, key.length() < 16 ? "unset-internal-key-unset" : key); }

    String raw(String path, String cacheKey) {
        Entry e = cache.get(cacheKey); long now = System.currentTimeMillis();
        if (e != null && now - e.at() < 60_000) return e.value();
        try { JsonNode n = client.get(path, JsonNode.class); String v = n.has("value") ? n.get("value").asText() : n.has("enabled") ? n.get("enabled").asText() : null; cache.put(cacheKey, new Entry(v, now)); return v; }
        catch (RuntimeException ex) { return e == null ? null : e.value(); }
    }

    public BigDecimal decimal(String key, BigDecimal fallback) { String v = raw("/api/internal/config/" + key, key); try { return v == null ? fallback : new BigDecimal(v); } catch (NumberFormatException e) { return fallback; } }
    public int integer(String key, int fallback) { String v = raw("/api/internal/config/" + key, key); try { return v == null ? fallback : new BigDecimal(v).intValue(); } catch (NumberFormatException e) { return fallback; } }
    public boolean flag(String key, String subject, boolean fallback) { String v = raw("/api/internal/config/flags/" + key + (subject == null ? "" : "?subject=" + subject), "flag:" + key + ":" + subject); return v == null ? fallback : Boolean.parseBoolean(v); }
}