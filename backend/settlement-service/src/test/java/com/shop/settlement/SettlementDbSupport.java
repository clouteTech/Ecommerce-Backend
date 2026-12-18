package com.shop.settlement;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * One real PostgreSQL for all settlement database tests (started once per test JVM and removed afterwards by Testcontainers).
 * Flyway applies the real migration and Hibernate validates every entity against it, so a mapping/schema mismatch fails here.
 * Nothing outside this container is ever contacted.
 */
public abstract class SettlementDbSupport {
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static { PG.start(); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("app.jwt-secret", () -> "settlement-test-secret-settlement-test-1234");
        r.add("app.access-ttl-seconds", () -> "900");
        r.add("app.internal-api-key", () -> "internal-key-0123456789");
        r.add("app.authz-url", () -> "http://127.0.0.1:1");
        r.add("app.order-url", () -> "http://127.0.0.1:1");
        r.add("app.returns-url", () -> "http://127.0.0.1:1");
        r.add("app.seller-url", () -> "http://127.0.0.1:1");
        r.add("app.default-commission-percent", () -> "10.00");
        r.add("app.seed-enabled", () -> "false");
    }

    /** Child rows first, so every test starts from an empty finance database. */
    public static void wipe(JdbcTemplate jdbc) {
        for (String t : new String[]{"settlement_refund_applied", "seller_payouts", "seller_commissions", "seller_settlements", "commission_rules", "outbox_events"}) jdbc.update("delete from " + t);
    }
}
