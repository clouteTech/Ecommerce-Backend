package com.shop.shipping.delivery.service;

import com.shop.shipping.delivery.api.dto.DeliveryDtos.LineStatus;
import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.service.InventoryGateway.StockOption;
import com.shop.shipping.delivery.service.InventoryGateway.Warehouse;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;

/**
 * Nearest eligible warehouse for one SKU and quantity:
 * operational (ACTIVE with a complete location) -> located (coordinates or pincode centroid) -> enough free stock (on hand - reserved)
 * -> nearest by distance. When the nearest has too little stock the next nearest is used. Read-only.
 */
@Service
public class WarehouseSelectionService {
    public record RankedWarehouse(StockOption option, GeoPoint point, DistanceCalculationService.Distance distance) {
        public String code() { return option.warehouseCode(); }
        public Warehouse warehouse() { return option.warehouse(); }
    }

    /** chosen is null unless status is DELIVERABLE; ranked lists every eligible warehouse that can supply the full quantity, nearest first. */
    public record Selection(LineStatus status, RankedWarehouse chosen, List<RankedWarehouse> ranked) {}

    private final DistanceCalculationService distances;
    public WarehouseSelectionService(DistanceCalculationService distances) { this.distances = distances; }

    /**
     * @param options    stock rows of this SKU in every warehouse
     * @param locate     resolves a warehouse to coordinates (its own, else its pincode's centroid); empty when unknown
     * @param ignoreStock true when the stock is already reserved for this order (checkout snapshot), so free stock is not required
     */
    public Selection select(GeoPoint destination, List<StockOption> options, int quantity, Function<Warehouse, Optional<GeoPoint>> locate, boolean ignoreStock) {
        if (options == null || options.isEmpty()) return new Selection(LineStatus.UNKNOWN_SKU, null, List.of());
        if (!ignoreStock) {
            int total = options.stream().mapToInt(StockOption::availableQuantity).sum();
            if (total <= 0) return new Selection(LineStatus.OUT_OF_STOCK, null, List.of());
            if (options.stream().noneMatch(o -> o.availableQuantity() >= quantity)) return new Selection(LineStatus.INSUFFICIENT_STOCK, null, List.of());
        }
        List<RankedWarehouse> ranked = new ArrayList<>();
        for (StockOption o : options) {
            if (o.warehouse() == null || !o.warehouse().active()) continue;                      // not operational or location not entered yet
            if (!ignoreStock && o.availableQuantity() < quantity) continue;                     // too little free stock here
            Optional<GeoPoint> p = locate.apply(o.warehouse());
            if (p.isEmpty()) continue;                                                          // cannot place the warehouse on the map
            ranked.add(new RankedWarehouse(o, p.get(), distances.distance(p.get(), destination)));
        }
        ranked.sort(Comparator.comparing((RankedWarehouse r) -> r.distance().km()).thenComparing(RankedWarehouse::code));
        if (ranked.isEmpty()) return new Selection(LineStatus.LOCATION_UNAVAILABLE, null, List.of());
        return new Selection(LineStatus.DELIVERABLE, ranked.get(0), List.copyOf(ranked));
    }

    static BigDecimal km(RankedWarehouse r) { return r == null ? null : r.distance().km(); }
}
