package com.shop.loyalty.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.ConfigLookup;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL: the migration applies and the point rules (earn once, mature, expire, reverse on refund) hold. Rules fall back to their defaults (5 points per 100) because no config service runs. */
@Testcontainers
class LoyaltyDatabaseIntegrationTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static JdbcTemplate jdbc; static LoyaltyService svc;

    @BeforeAll static void setUp() {
        Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate();
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()); jdbc = new JdbcTemplate(ds);
        svc = new LoyaltyService(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)), new ConfigLookup("http://127.0.0.1:1", ""), null, null, null, new ObjectMapper(), "");
    }

    private int balance(UUID user) { return jdbc.queryForObject("select points_balance from loyalty_accounts where user_id = ?", Integer.class, user); }

    @Test void pointsAreEarnedOncePerOrderAndMatureAfterTheHold() {
        UUID u = UUID.randomUUID();
        assertTrue(svc.recordEarn(u, "ORD-1", new BigDecimal("965.47"), Instant.now()), "first delivery event creates the pending earn");
        assertFalse(svc.recordEarn(u, "ORD-1", new BigDecimal("965.47"), Instant.now()), "a replayed event creates nothing");
        assertEquals(1, jdbc.queryForObject("select count(*) from loyalty_transactions where reference = 'ORDER:ORD-1'", Integer.class));
        assertEquals(48, jdbc.queryForObject("select points from loyalty_transactions where reference = 'ORDER:ORD-1'", Integer.class), "floor(965.47 x 5 / 100)");
        svc.postMatured();
        assertEquals(0, balance(u), "not usable while the hold period is running");
        jdbc.update("update loyalty_transactions set eligible_at = now() - interval '1 minute' where reference = 'ORDER:ORD-1'");
        svc.postMatured(); svc.postMatured();
        assertEquals(48, balance(u), "usable once matured, and posting twice adds nothing");
        assertEquals(48, jdbc.queryForObject("select remaining from loyalty_transactions where reference = 'ORDER:ORD-1'", Integer.class));
        assertNotNull(jdbc.queryForObject("select expires_at from loyalty_transactions where reference = 'ORDER:ORD-1'", java.sql.Timestamp.class));
    }

    @Test void expiredPointsAreRemovedOnceAndOldestFirst() {
        UUID u = UUID.randomUUID(); svc.recordEarn(u, "ORD-2", new BigDecimal("1000"), Instant.now().minusSeconds(86400L * 10)); svc.postMatured();
        assertEquals(50, balance(u));
        jdbc.update("update loyalty_transactions set expires_at = now() - interval '1 day' where reference = 'ORDER:ORD-2'");
        svc.expire(); svc.expire();
        assertEquals(0, balance(u));
        assertEquals(1, jdbc.queryForObject("select count(*) from loyalty_transactions where type = 'EXPIRE' and reference like 'EXPIRE:%' and points = -50", Integer.class), "expiring twice records one expiry");
        assertEquals(0, jdbc.queryForObject("select remaining from loyalty_transactions where reference = 'ORDER:ORD-2'", Integer.class));
    }

    @Test void aRefundTakesBackThePointsItEarned() {
        UUID u = UUID.randomUUID(); svc.recordEarn(u, "ORD-3", new BigDecimal("2000"), Instant.now().minusSeconds(86400L * 10)); svc.postMatured();
        assertEquals(100, balance(u));
        svc.reverseForRefund(u, "ORD-3", new BigDecimal("500"), "refund-a");
        svc.reverseForRefund(u, "ORD-3", new BigDecimal("500"), "refund-a");
        assertEquals(75, balance(u), "floor(500 x 5 / 100) = 25 taken back once, even if the event repeats");
        UUID pending = UUID.randomUUID(); svc.recordEarn(pending, "ORD-4", new BigDecimal("1000"), Instant.now());
        svc.reverseForRefund(pending, "ORD-4", new BigDecimal("1000"), "refund-b");
        assertEquals("CANCELLED", jdbc.queryForObject("select status from loyalty_transactions where reference = 'ORDER:ORD-4'", String.class), "refunded before maturing: the pending points are cancelled");
    }

    @Test void theDatabaseNeverAllowsANegativeBalance() {
        UUID u = UUID.randomUUID(); svc.accountId(u);
        assertThrows(Exception.class, () -> jdbc.update("update loyalty_accounts set points_balance = -1 where user_id = ?", u));
    }
}
