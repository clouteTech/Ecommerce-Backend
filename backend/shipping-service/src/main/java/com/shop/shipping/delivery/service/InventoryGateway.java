package com.shop.shipping.delivery.service;

import com.shop.common.client.InternalClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Read-only view of inventory-service's stock and warehouse locations over its internal REST API (inventory_db is never read directly).
 * Nothing is reserved here: reservation happens only at checkout through inventory-service's own reserve endpoint.
 */
@Component
public class InventoryGateway {
    public record Warehouse(String warehouseCode, String warehouseName, String city, String state, String pincode, BigDecimal latitude, BigDecimal longitude,
                            int processingDays, LocalTime cutoffTime, String activeStatus, boolean locationComplete) {
        public boolean active() { return "ACTIVE".equals(activeStatus) && locationComplete; }
    }
    public record StockOption(String sku, String productId, String sellerId, String warehouseCode, int availableQuantity, Warehouse warehouse) {}

    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9-]{1,60}$");
    private final InternalClient inventory;
    public InventoryGateway(@Qualifier("inventoryClient") InternalClient inventory) { this.inventory = inventory; }

    public List<StockOption> forSkus(List<String> skus) {
        // SKUs are letters, digits and hyphens, so they go into the URL as they are. Pre-encoding them would be encoded a
        // second time by RestClient's URI template ("," -> %2C -> %252C) and inventory would see one unknown SKU.
        List<String> safe = skus.stream().filter(k -> k != null && SAFE.matcher(k).matches()).distinct().toList();
        if (safe.isEmpty()) return List.of();
        StockOption[] r = inventory.get("/api/internal/inventory/fulfilment-options?skus=" + String.join(",", safe), StockOption[].class);
        return r == null ? List.of() : Arrays.asList(r);
    }

    public List<StockOption> forProduct(String productId) {
        if (productId == null || !SAFE.matcher(productId).matches()) return List.of();
        StockOption[] r = inventory.get("/api/internal/inventory/fulfilment-options?productId=" + productId, StockOption[].class);
        return r == null ? List.of() : Arrays.asList(r);
    }
}
