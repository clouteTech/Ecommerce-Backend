package com.shop.notification;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * One real PostgreSQL for all notification database tests (started once per test JVM, removed afterwards by Testcontainers).
 * Flyway applies the real migrations and Hibernate validates every entity against them. Nothing outside the container is contacted.
 */
public abstract class NotificationDbSupport {
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static { PG.start(); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("app.jwt-secret", () -> "notification-test-secret-notification-1234");
        r.add("app.access-ttl-seconds", () -> "900");
        r.add("app.internal-api-key", () -> "internal-key-0123456789");
        r.add("app.authz-url", () -> "http://127.0.0.1:1");
        r.add("app.identity-url", () -> "http://127.0.0.1:1");
        r.add("app.customer-url", () -> "http://127.0.0.1:1");
        r.add("app.seller-url", () -> "http://127.0.0.1:1");
        r.add("app.order-url", () -> "http://127.0.0.1:1");
        r.add("app.mail-from", () -> "no-reply@shop.local");
        r.add("app.app-base-url", () -> "http://app.test");
    }

    public static void wipe(JdbcTemplate jdbc) {
        for (String t : new String[]{"notifications", "processed_events", "notification_templates", "outbox_events"}) jdbc.update("delete from " + t);
    }
}
