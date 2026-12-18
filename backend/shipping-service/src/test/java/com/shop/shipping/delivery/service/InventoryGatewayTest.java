package com.shop.shipping.delivery.service;

import com.shop.common.client.InternalClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Talks to a real local HTTP server so the query string inventory-service receives is checked exactly. */
class InventoryGatewayTest {
    private HttpServer server;
    private final AtomicReference<String> query = new AtomicReference<>();
    private InventoryGateway gateway;

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/internal/inventory/fulfilment-options", ex -> {
            query.set(ex.getRequestURI().getRawQuery());
            byte[] body = "[{\"sku\":\"AERO-15-I7\",\"productId\":\"p\",\"sellerId\":\"s\",\"warehouseCode\":\"WH-DEL-01\",\"availableQuantity\":3,\"warehouse\":null}]".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length); ex.getResponseBody().write(body); ex.close();
        });
        server.start();
        gateway = new InventoryGateway(new InternalClient("Inventory service", "http://127.0.0.1:" + server.getAddress().getPort(), "k"));
    }
    @AfterEach void stop() { server.stop(0); }

    @Test void severalSkusReachInventoryAsOneCommaSeparatedList() {
        List<InventoryGateway.StockOption> r = gateway.forSkus(List.of("AERO-15-I7", "ZEN-14-I5", "AERO-15-I7"));
        String q = query.get();
        assertTrue(q.equals("skus=AERO-15-I7,ZEN-14-I5") || q.equals("skus=AERO-15-I7%2CZEN-14-I5"), q);   // never %252C
        assertEquals(1, r.size());
        assertEquals(3, r.get(0).availableQuantity());
    }

    @Test void unsafeSkusAreNotSent() {
        assertEquals(List.of(), gateway.forSkus(List.of("bad sku&x=1")));
        assertNull(query.get());
        gateway.forSkus(List.of("bad sku", "ZEN-14-I5"));
        assertEquals("skus=ZEN-14-I5", query.get());
    }
}
