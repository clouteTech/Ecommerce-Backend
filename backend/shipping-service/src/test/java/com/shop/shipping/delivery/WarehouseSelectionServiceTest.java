package com.shop.shipping.delivery;

import com.shop.shipping.delivery.api.dto.DeliveryDtos.LineStatus;
import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.service.HaversineDistanceCalculationService;
import com.shop.shipping.delivery.service.InventoryGateway.StockOption;
import com.shop.shipping.delivery.service.InventoryGateway.Warehouse;
import com.shop.shipping.delivery.service.WarehouseSelectionService;
import com.shop.shipping.delivery.service.WarehouseSelectionService.Selection;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class WarehouseSelectionServiceTest {
    static final GeoPoint BENGALURU = new GeoPoint(12.979704, 77.594695);
    final WarehouseSelectionService svc = new WarehouseSelectionService(new HaversineDistanceCalculationService());
    final Function<Warehouse, Optional<GeoPoint>> locate = w -> Optional.ofNullable(GeoPoint.of(w.latitude(), w.longitude()));

    static Warehouse wh(String code, double lat, double lon, String status) {
        return new Warehouse(code, code + " warehouse", "City", "State", "600001", BigDecimal.valueOf(lat), BigDecimal.valueOf(lon), 1, LocalTime.of(14, 0), status, true);
    }
    static StockOption opt(String code, int available, Warehouse w) { return new StockOption("SKU-1", "p1", "s1", code, available, w); }

    final Warehouse chennai = wh("WH-CHN", 13.083950, 80.271857, "ACTIVE"), mumbai = wh("WH-MUM", 18.993810, 72.854669, "ACTIVE"), delhi = wh("WH-DEL", 28.628982, 77.219272, "ACTIVE");

    @Test void picksTheNearestWarehouseWithStock() {
        Selection s = svc.select(BENGALURU, List.of(opt("WH-DEL", 9, delhi), opt("WH-MUM", 9, mumbai), opt("WH-CHN", 9, chennai)), 1, locate, false);
        assertEquals(LineStatus.DELIVERABLE, s.status());
        assertEquals("WH-CHN", s.chosen().code());
        assertEquals(new BigDecimal("290.3"), s.chosen().distance().km());
        assertEquals(List.of("WH-CHN", "WH-MUM", "WH-DEL"), s.ranked().stream().map(WarehouseSelectionService.RankedWarehouse::code).toList());
    }

    @Test void fallsBackToTheNextNearestWhenTheNearestHasTooLittle() {
        Selection s = svc.select(BENGALURU, List.of(opt("WH-CHN", 1, chennai), opt("WH-MUM", 5, mumbai), opt("WH-DEL", 5, delhi)), 3, locate, false);
        assertEquals("WH-MUM", s.chosen().code());
        assertEquals(2, s.ranked().size());
    }

    @Test void zeroStockEverywhereIsOutOfStock() {
        assertEquals(LineStatus.OUT_OF_STOCK, svc.select(BENGALURU, List.of(opt("WH-CHN", 0, chennai), opt("WH-MUM", 0, mumbai)), 1, locate, false).status());
    }

    @Test void noSingleWarehouseWithEnoughIsInsufficient() {
        assertEquals(LineStatus.INSUFFICIENT_STOCK, svc.select(BENGALURU, List.of(opt("WH-CHN", 2, chennai), opt("WH-MUM", 2, mumbai)), 3, locate, false).status());
    }

    @Test void inactiveAndUnlocatedWarehousesAreNotEligible() {
        Warehouse closed = wh("WH-CHN", 13.08, 80.27, "INACTIVE");
        Warehouse pending = new Warehouse("MAIN", null, null, null, null, null, null, 1, null, "PENDING_LOCATION", false);
        Selection s = svc.select(BENGALURU, List.of(opt("WH-CHN", 9, closed), opt("MAIN", 9, pending)), 1, locate, false);
        assertEquals(LineStatus.LOCATION_UNAVAILABLE, s.status());
        assertNull(s.chosen());
    }

    @Test void warehouseWithoutCoordinatesUsesTheResolverAndIsSkippedWhenItFails() {
        Warehouse noCoords = new Warehouse("WH-X", "X", "Chennai", "Tamil Nadu", "600001", null, null, 1, null, "ACTIVE", true);
        Selection viaPincode = svc.select(BENGALURU, List.of(opt("WH-X", 4, noCoords)), 1, w -> Optional.of(new GeoPoint(13.083950, 80.271857)), false);
        assertEquals(new BigDecimal("290.3"), viaPincode.chosen().distance().km());
        assertEquals(LineStatus.LOCATION_UNAVAILABLE, svc.select(BENGALURU, List.of(opt("WH-X", 4, noCoords)), 1, w -> Optional.empty(), false).status());
    }

    @Test void unknownSku() { assertEquals(LineStatus.UNKNOWN_SKU, svc.select(BENGALURU, List.of(), 1, locate, false).status()); }

    @Test void alreadyReservedStockIsNotRequiredAgain() {
        // at checkout the item's units are reserved, so free stock is 0 - the snapshot must still be computed for that warehouse
        assertEquals(LineStatus.DELIVERABLE, svc.select(BENGALURU, List.of(opt("WH-MUM", 0, mumbai)), 2, locate, true).status());
    }
}
