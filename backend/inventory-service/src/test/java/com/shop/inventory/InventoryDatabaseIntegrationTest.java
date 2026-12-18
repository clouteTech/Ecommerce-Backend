package com.shop.inventory;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.*;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL (Testcontainers): the shipped Flyway migration applies, and the guarded reserve statement never oversells. */
@Testcontainers
class InventoryDatabaseIntegrationTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    @BeforeAll static void migrate() { Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate(); }

    private Connection conn() throws SQLException { return DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()); }

    private UUID item(int onHand) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("insert into inventory_items(id,seller_id,product_id,sku,quantity_on_hand) values (?,?,?,?,?)")) {
            ps.setObject(1, id); ps.setObject(2, UUID.randomUUID()); ps.setString(3, "p1"); ps.setString(4, "SKU-" + id); ps.setInt(5, onHand); ps.executeUpdate();
        }
        return id;
    }

    @Test void schemaHasExpectedTables() throws Exception {
        try (Connection c = conn(); ResultSet rs = c.createStatement().executeQuery("select count(*) from information_schema.tables where table_schema='public' and table_name in ('inventory_items','inventory_movements','inventory_reservations','outbox_events')")) {
            rs.next(); assertEquals(4, rs.getInt(1));
        }
    }

    @Test void concurrentReservationsNeverOversell() throws Exception {
        UUID id = item(3); int racers = 12; AtomicInteger won = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(racers); CountDownLatch go = new CountDownLatch(1); var futures = new java.util.ArrayList<Future<?>>();
        for (int i = 0; i < racers; i++) futures.add(pool.submit(() -> {
            go.await();
            try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("update inventory_items set quantity_reserved = quantity_reserved + ? where id = ? and quantity_on_hand - quantity_reserved >= ?")) {
                ps.setInt(1, 1); ps.setObject(2, id); ps.setInt(3, 1); if (ps.executeUpdate() == 1) won.incrementAndGet();
            }
            return null;
        }));
        go.countDown(); for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS); pool.shutdown();
        assertEquals(3, won.get());
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("select quantity_reserved from inventory_items where id=?")) { ps.setObject(1, id); ResultSet rs = ps.executeQuery(); rs.next(); assertEquals(3, rs.getInt(1)); }
    }

    @Test void databaseRefusesReservedAboveOnHand() throws Exception {
        UUID id = item(2);
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("update inventory_items set quantity_reserved = 5 where id = ?")) { ps.setObject(1, id); assertThrows(SQLException.class, ps::executeUpdate); }
    }
}
