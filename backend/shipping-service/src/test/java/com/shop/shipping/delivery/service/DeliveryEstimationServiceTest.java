package com.shop.shipping.delivery.service;

import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.*;
import com.shop.shipping.delivery.config.DeliveryProperties;
import com.shop.shipping.delivery.domain.DeliveryEntities.DeliveryEstimationRule;
import com.shop.shipping.delivery.domain.DeliveryEntities.DeliveryHoliday;
import com.shop.shipping.delivery.domain.DeliveryEntities.PincodeServiceability;
import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.repo.DeliveryEstimationRuleRepository;
import com.shop.shipping.delivery.repo.DeliveryHolidayRepository;
import com.shop.shipping.delivery.service.InventoryGateway.StockOption;
import com.shop.shipping.delivery.service.InventoryGateway.Warehouse;
import com.shop.shipping.delivery.service.PincodeDirectoryService.PincodeInfo;
import com.shop.shipping.delivery.service.PincodeServiceabilityService.Serviceability;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The whole pipeline with real distance, selection and calendar logic; only I/O (inventory, directory, repositories) is mocked. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryEstimationServiceTest {
    @Mock PincodeServiceabilityService serviceability;
    @Mock InventoryGateway inventory;
    @Mock PincodeDirectoryService directory;
    @Mock DeliveryEstimationRuleRepository rules;
    @Mock DeliveryHolidayRepository holidays;
    DeliveryEstimationService svc;

    // Thursday 17 Dec 2026, 10:00 IST (before the 14:00 cut-off)
    static final Instant NOW = Instant.parse("2026-12-17T04:30:00Z");
    static final PincodeInfo BENGALURU = new PincodeInfo("560001", true, new GeoPoint(12.979704, 77.594695), "Sampangirama Nagar", "Bengaluru Urban", "Karnataka");
    static final Warehouse CHENNAI = new Warehouse("WH-CHN-01", "Chennai FC", "Chennai", "Tamil Nadu", "600001", new BigDecimal("13.083950"), new BigDecimal("80.271857"), 1, LocalTime.of(14, 0), "ACTIVE", true);
    static final Warehouse MUMBAI = new Warehouse("WH-MUM-01", "Mumbai FC", "Mumbai", "Maharashtra", "400001", new BigDecimal("18.993810"), new BigDecimal("72.854669"), 1, LocalTime.of(14, 0), "ACTIVE", true);

    @BeforeEach void setUp() {
        DeliveryProperties p = new DeliveryProperties("Asia/Kolkata", LocalTime.of(14, 0), true, 24, "haversine", new DeliveryProperties.Geocoding("none", "", "", 0, 0, 1000, 7));
        svc = new DeliveryEstimationService(serviceability, inventory, new WarehouseSelectionService(new HaversineDistanceCalculationService()), new DeliveryDateCalculationService(p),
                directory, rules, holidays, p, Clock.fixed(NOW, ZoneOffset.UTC));
        when(serviceability.check(eq("560001"), any())).thenReturn(serviceable(0));
        when(rules.findByShippingMethodAndActiveTrueOrderByMinKmAsc("STANDARD")).thenReturn(standardBands());
        DeliveryHoliday xmas = new DeliveryHoliday(); xmas.setHolidayDate(LocalDate.parse("2026-12-25")); xmas.setName("Christmas Day");
        when(holidays.applicable(any(), any(), anyCollection())).thenReturn(List.of(xmas));
    }

    static Serviceability serviceable(int extraDays) {
        PincodeServiceability r = new PincodeServiceability(); r.setPincodePrefix("560"); r.setServiceable(true); r.setCodAvailable(true); r.setAdditionalTransitDays(extraDays);
        return new Serviceability(BENGALURU, PincodeStatus.SERVICEABLE, "Delivery available to 560001.", r, List.of("BLUEDART"));
    }

    static List<DeliveryEstimationRule> standardBands() {
        int[][] b = {{0, 50, 1, 2}, {50, 200, 2, 3}, {200, 500, 3, 5}, {500, 1000, 5, 7}, {1000, -1, 7, 10}};
        return java.util.Arrays.stream(b).map(x -> { DeliveryEstimationRule r = new DeliveryEstimationRule(); r.setShippingMethod("STANDARD"); r.setMinKm(BigDecimal.valueOf(x[0]));
            r.setMaxKm(x[1] < 0 ? null : BigDecimal.valueOf(x[1])); r.setMinDays(x[2]); r.setMaxDays(x[3]); return r; }).toList();
    }

    static StockOption stock(String sku, Warehouse w, int available) { return new StockOption(sku, "p-" + sku, "seller-1", w.warehouseCode(), available, w); }
    static DeliveryEstimationService.Item item(String sku, int q) { return new DeliveryEstimationService.Item(sku, q, null); }

    @Test void chennaiToBengaluruUses200To500KmBand() {
        when(inventory.forSkus(List.of("AERO-15-I5"))).thenReturn(List.of(stock("AERO-15-I5", CHENNAI, 12)));
        EstimateResponse r = svc.estimate("560001", List.of(item("AERO-15-I5", 1)), null).response();
        assertTrue(r.serviceable()); assertTrue(r.deliverable()); assertFalse(r.splitShipment());
        LineEstimate l = r.deliveryEstimates().get(0);
        assertEquals("WH-CHN-01", l.warehouseCode()); assertEquals(new BigDecimal("290.3"), l.distanceKm());
        assertEquals(3, l.minDeliveryDays()); assertEquals(5, l.maxDeliveryDays());
        assertEquals(LocalDate.parse("2026-12-18"), l.estimatedDispatchDate());           // 1 processing day
        assertEquals(LocalDate.parse("2026-12-22"), l.estimatedDeliveryStart());          // Sat 19, Mon 21, Tue 22 (Sunday skipped)
        assertEquals(LocalDate.parse("2026-12-24"), l.estimatedDeliveryEnd());
        assertEquals("STRAIGHT_LINE", r.distanceBasis());
    }

    @Test void itemsInDifferentWarehousesBecomeASplitShipment() {
        when(inventory.forSkus(anyList())).thenReturn(List.of(stock("AERO-15-I5", CHENNAI, 12), stock("AERO-15-I7", MUMBAI, 3)));
        EstimateResponse r = svc.estimate("560001", List.of(item("AERO-15-I5", 1), item("AERO-15-I7", 1)), "STANDARD").response();
        assertTrue(r.splitShipment()); assertEquals(2, r.shipments().size());
        LineEstimate mumbai = r.deliveryEstimates().get(1);
        assertEquals(new BigDecimal("838.8"), mumbai.distanceKm()); assertEquals(5, mumbai.minDeliveryDays()); assertEquals(7, mumbai.maxDeliveryDays());
        assertEquals(LocalDate.parse("2026-12-28"), mumbai.estimatedDeliveryEnd());       // Christmas (25th) and Sunday 27th skipped
        assertEquals(LocalDate.parse("2026-12-28"), r.estimatedDeliveryEnd());            // overall window = the later parcel
    }

    @Test void nearestWarehouseWinsWhenStockIsEverywhere() {
        when(inventory.forSkus(anyList())).thenReturn(List.of(stock("X-1", MUMBAI, 5), stock("X-1", CHENNAI, 5)));
        DeliveryEstimationService.Result r = svc.estimate("560001", List.of(item("X-1", 2)), null);
        assertEquals("WH-CHN-01", r.response().deliveryEstimates().get(0).warehouseCode());
        assertEquals(List.of("WH-CHN-01", "WH-MUM-01"), r.plan().get(0).preferredWarehouses());   // reservation tries nearest first
    }

    @Test void remoteAreaExtraDaysAreAdded() {
        when(serviceability.check(eq("560001"), any())).thenReturn(serviceable(2));
        when(inventory.forSkus(anyList())).thenReturn(List.of(stock("X-1", CHENNAI, 5)));
        LineEstimate l = svc.estimate("560001", List.of(item("X-1", 1)), null).response().deliveryEstimates().get(0);
        assertEquals(5, l.minDeliveryDays()); assertEquals(7, l.maxDeliveryDays());
    }

    @Test void warehouseWithoutCoordinatesUsesItsPincodeCentroid() {
        Warehouse noCoords = new Warehouse("MAIN", "Main", "Chennai", "Tamil Nadu", "600001", null, null, 0, LocalTime.of(14, 0), "ACTIVE", true);
        when(directory.pointOf("600001")).thenReturn(Optional.of(new GeoPoint(13.083950, 80.271857)));
        when(inventory.forSkus(anyList())).thenReturn(List.of(stock("ZEN-14-I5", noCoords, 50)));
        LineEstimate l = svc.estimate("560001", List.of(item("ZEN-14-I5", 1)), null).response().deliveryEstimates().get(0);
        assertEquals(new BigDecimal("290.3"), l.distanceKm());
    }

    @Test void stockOnlyInAWarehouseWithoutALocationCannotBeEstimated() {
        Warehouse pending = new Warehouse("MAIN", null, null, null, null, null, null, 1, null, "PENDING_LOCATION", false);
        when(inventory.forSkus(anyList())).thenReturn(List.of(stock("QA-PHX1-BLK", pending, 40)));
        EstimateResponse r = svc.estimate("560001", List.of(item("QA-PHX1-BLK", 1)), null).response();
        assertTrue(r.serviceable()); assertFalse(r.deliverable());
        assertEquals(LineStatus.LOCATION_UNAVAILABLE, r.deliveryEstimates().get(0).status());
    }

    @Test void zeroAndInsufficientStock() {
        when(inventory.forSkus(anyList())).thenReturn(List.of(stock("A-1", CHENNAI, 0), stock("B-1", CHENNAI, 3)));
        EstimateResponse r = svc.estimate("560001", List.of(item("A-1", 1), item("B-1", 5)), null).response();
        assertFalse(r.deliverable());
        assertEquals(LineStatus.OUT_OF_STOCK, r.deliveryEstimates().get(0).status());
        assertEquals(LineStatus.INSUFFICIENT_STOCK, r.deliveryEstimates().get(1).status());
        assertNull(r.estimatedDeliveryEnd());
    }

    @Test void nonServiceablePincodeStopsBeforeStockLookup() {
        when(serviceability.check(eq("682001"), any())).thenReturn(new Serviceability(new PincodeInfo("682001", true, new GeoPoint(9.97, 76.28), "Ernakulam", "Ernakulam", "Kerala"),
                PincodeStatus.NOT_SERVICEABLE, "Sorry, we do not deliver to 682001 yet.", null, List.of()));
        EstimateResponse r = svc.estimate("682001", List.of(item("A-1", 1)), null).response();
        assertFalse(r.serviceable()); assertEquals(PincodeStatus.NOT_SERVICEABLE, r.status()); assertTrue(r.deliveryEstimates().isEmpty());
        verifyNoInteractions(inventory);
    }

    @Test void missingRulesAreAConfigurationError() {
        when(rules.findByShippingMethodAndActiveTrueOrderByMinKmAsc("EXPRESS")).thenReturn(List.of());
        ApiException e = assertThrows(ApiException.class, () -> svc.estimate("560001", List.of(item("A-1", 1)), "EXPRESS"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.status()); assertEquals("DELIVERY_RULES_MISSING", e.code());
    }

    @Test void bandBoundariesAreInclusiveAtTheTop() {
        List<DeliveryEstimationRule> b = standardBands();
        assertEquals(1, DeliveryEstimationService.band(b, new BigDecimal("50.0"), "STANDARD").getMinDays());
        assertEquals(2, DeliveryEstimationService.band(b, new BigDecimal("50.1"), "STANDARD").getMinDays());
        assertEquals(7, DeliveryEstimationService.band(b, new BigDecimal("2500"), "STANDARD").getMinDays());
    }

    @Test void reservedWarehouseIsUsedEvenWithNoFreeStockLeft() {
        when(inventory.forSkus(anyList())).thenReturn(List.of(stock("X-1", CHENNAI, 9), stock("X-1", MUMBAI, 0)));
        EstimateResponse r = svc.estimate("560001", List.of(new DeliveryEstimationService.Item("X-1", 1, "WH-MUM-01")), null, NOW, null).response();
        assertEquals("WH-MUM-01", r.deliveryEstimates().get(0).warehouseCode());
    }

    @Test void sameSkuTwiceIsMerged() {
        when(inventory.forSkus(anyList())).thenReturn(List.of(stock("X-1", CHENNAI, 3)));
        EstimateResponse r = svc.estimate("560001", List.of(item("x-1", 1), item("X-1", 2)), null).response();
        assertEquals(1, r.deliveryEstimates().size()); assertEquals(3, r.deliveryEstimates().get(0).quantity());
    }
}
