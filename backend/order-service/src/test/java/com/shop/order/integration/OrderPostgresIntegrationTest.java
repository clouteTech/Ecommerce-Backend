package com.shop.order.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.*;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real PostgreSQL via Testcontainers: the shipped Flyway migrations apply and the database enforces the order invariants.
 * Needs a Docker daemon; without one the class is skipped (reported as skipped, not passed).
 */
@Testcontainers(disabledWithoutDocker = true)
class OrderPostgresIntegrationTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    @BeforeAll static void migrate() { Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate(); }

    private Connection conn() throws SQLException { return DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()); }

    private UUID insertOrder(String number, UUID checkout, String status, String method) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("insert into orders(id,order_number,user_id,status,subtotal,total,checkout_id,payment_method) values (?,?,?,?,10,10,?,?)")) {
            ps.setObject(1, id); ps.setString(2, number); ps.setObject(3, UUID.randomUUID()); ps.setString(4, status); ps.setObject(5, checkout); ps.setString(6, method); ps.executeUpdate();
        }
        return id;
    }

    @Test void duplicateOrderNumberIsRejected() throws Exception {
        insertOrder("DUP-1", UUID.randomUUID(), "CONFIRMED", "COD");
        assertThrows(SQLException.class, () -> insertOrder("DUP-1", UUID.randomUUID(), "CONFIRMED", "COD"));
    }
    @Test void secondOrderForSameCheckoutIsRejected() throws Exception {
        UUID checkout = UUID.randomUUID(); insertOrder("CHK-1", checkout, "CONFIRMED", "COD");
        assertThrows(SQLException.class, () -> insertOrder("CHK-2", checkout, "CONFIRMED", "COD"));
    }
    @Test void invalidStatusAndPaymentMethodAreRejected() {
        assertThrows(SQLException.class, () -> insertOrder("BAD-1", UUID.randomUUID(), "TELEPORTED", "COD"));
        assertThrows(SQLException.class, () -> insertOrder("BAD-2", UUID.randomUUID(), "CONFIRMED", "BARTER"));
    }
    @Test void orderItemRequiresExistingOrderAndPositiveQuantity() throws Exception {
        UUID o = insertOrder("ITM-1", UUID.randomUUID(), "CONFIRMED", "COD");
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("insert into order_items(id,order_id,sku,product_id,seller_id,title,quantity,unit_price,line_total) values (?,?,?,?,?,?,?,?,?)")) {
            ps.setObject(1, UUID.randomUUID()); ps.setObject(2, UUID.randomUUID()); ps.setString(3, "s"); ps.setString(4, "p"); ps.setString(5, "x"); ps.setString(6, "t"); ps.setInt(7, 1); ps.setBigDecimal(8, java.math.BigDecimal.TEN); ps.setBigDecimal(9, java.math.BigDecimal.TEN);
            assertThrows(SQLException.class, ps::executeUpdate, "unknown order must violate the foreign key");
            ps.setObject(2, o); ps.setInt(7, 0);
            assertThrows(SQLException.class, ps::executeUpdate, "zero quantity must violate the check constraint");
        }
    }
    @Test void dailyRevenueQueryRunsOnPostgreSql() throws Exception {
        insertOrder("DAY-1", UUID.randomUUID(), "CONFIRMED", "COD"); insertOrder("DAY-2", UUID.randomUUID(), "CANCELLED", "COD");
        try (Connection c = conn(); ResultSet rs = c.createStatement().executeQuery("select cast(created_at as date) d, count(*) n, coalesce(sum(total),0) s from orders where created_at >= now() - interval '1 day' and status not in ('CANCELLED','PENDING_PAYMENT') group by 1 order by 1")) {
            assertTrue(rs.next()); assertTrue(rs.getLong("n") >= 1);
        }
    }
}
