package com.shop.config.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.*;
import java.util.concurrent.*;

/** Live health of every service (calls each /actuator/health in parallel, 2 s timeout) for the System health page. */
@Service
public class HealthService {
    static final Map<String, String> SERVICES = new LinkedHashMap<>() {{
        put("api-gateway", "8090"); put("identity", "8101"); put("authorization", "8102"); put("admin", "8103"); put("seller", "8104"); put("catalog", "8105"); put("inventory", "8106"); put("guest", "8107"); put("customer", "8108"); put("cart", "8109");
        put("order", "8110"); put("payment", "8111"); put("shipping", "8112"); put("returns", "8113"); put("settlement", "8114"); put("notification", "8115"); put("audit", "8116"); put("search", "8117"); put("platform-config", "8118"); put("loyalty", "8120"); put("support", "8121"); put("analytics", "8122"); put("pricing", "8119"); }};
    private final InternalClient authz; private final RestClient http;
    public HealthService(@Qualifier("authzClient") InternalClient authz) { this.authz = authz; var f = new org.springframework.http.client.SimpleClientHttpRequestFactory(); f.setConnectTimeout(1500); f.setReadTimeout(2000); this.http = RestClient.builder().requestFactory(f).build(); }
    record Decision(boolean allowed, String reason, String policy) {}

    public List<Map<String, Object>> check(AuthUser u) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "MANAGE_PLATFORM_CONFIG", "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_PLATFORM_CONFIG permission");
        String host = System.getenv().getOrDefault("SERVICE_HOST", "localhost");
        ExecutorService ex = Executors.newFixedThreadPool(10); List<Future<Map<String, Object>>> fs = new ArrayList<>();
        for (var e : SERVICES.entrySet()) fs.add(ex.submit(() -> { long t = System.nanoTime(); String st = "DOWN"; try { String body = http.get().uri("http://" + host + ":" + e.getValue() + "/actuator/health").retrieve().body(String.class); st = body != null && body.contains("\"UP\"") ? "UP" : "DEGRADED"; } catch (Exception ignored) { }
            return Map.<String, Object>of("service", e.getKey(), "port", e.getValue(), "status", st, "ms", (System.nanoTime() - t) / 1_000_000); }));
        List<Map<String, Object>> out = new ArrayList<>(); for (var f : fs) { try { out.add(f.get(5, TimeUnit.SECONDS)); } catch (Exception e) { out.add(Map.of("service", "?", "status", "DOWN")); } }
        ex.shutdown(); return out;
    }
}