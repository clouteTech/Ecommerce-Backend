package com.shop.inventory.service;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.inventory.api.dto.WarehouseDtos.FulfilmentOption;
import com.shop.inventory.api.dto.WarehouseDtos.PincodeCheck;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationRequest;
import com.shop.inventory.domain.Entities.Item;
import com.shop.inventory.domain.WarehouseLocation;
import com.shop.inventory.domain.repo.ItemRepository;
import com.shop.inventory.domain.repo.WarehouseLocationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WarehouseLocationServiceTest {
    @Mock WarehouseLocationRepository warehouses;
    @Mock ItemRepository items;
    @Mock Downstream down;
    @Mock PincodeDirectoryClient pincodes;
    final Clock clock = Clock.fixed(Instant.parse("2026-12-17T08:00:00Z"), ZoneOffset.UTC);
    WarehouseLocationService svc;
    final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @BeforeEach void setUp() { svc = new WarehouseLocationService(warehouses, items, down, pincodes, new WarehouseLocationValidator(25), clock); }

    static Item item(String sku, String wh, int onHand, int reserved) {
        Item i = new Item(); i.setId(UUID.randomUUID()); i.setSellerId(UUID.randomUUID()); i.setProductId("p1"); i.setSku(sku); i.setWarehouseCode(wh); i.setQuantityOnHand(onHand); i.setQuantityReserved(reserved); return i;
    }

    @Test void availableIsOnHandMinusReservedNotTheLowStockThreshold() {
        Item qa = item("QA-PHX1-BLK", "MAIN", 50, 10); qa.setLowStockThreshold(9);   // the real MAIN row: 50 on hand, 10 reserved
        when(items.findBySkuInOrderBySkuAscWarehouseCodeAsc(List.of("QA-PHX1-BLK"))).thenReturn(List.of(qa));
        WarehouseLocation main = new WarehouseLocation(); main.setWarehouseId(UUID.randomUUID()); main.setWarehouseCode("MAIN");   // PENDING_LOCATION
        when(warehouses.findByWarehouseCodeIn(anySet())).thenReturn(List.of(main));
        FulfilmentOption o = svc.fulfilmentOptions(List.of("qa-phx1-blk"), null).get(0);
        assertEquals(40, o.availableQuantity());
        assertEquals("PENDING_LOCATION", o.warehouse().activeStatus()); assertFalse(o.warehouse().locationComplete());
    }

    @Test void unregisteredWarehouseComesBackWithoutLocation() {
        when(items.findByProductIdOrderBySkuAscWarehouseCodeAsc("p1")).thenReturn(List.of(item("A-1", "WH-NEW", 5, 0)));
        when(warehouses.findByWarehouseCodeIn(anySet())).thenReturn(List.of());
        assertNull(svc.fulfilmentOptions(List.of(), "p1").get(0).warehouse());
    }

    @Test void needsSkusOrProduct() { assertThrows(ApiException.class, () -> svc.fulfilmentOptions(List.of(), null)); }

    // real directory entry for 400001 (shipping-service V3); names/addresses below are test placeholders
    static final PincodeCheck P400001 = new PincodeCheck("400001", "FOUND", "F/S Ward", "Mumbai City District", "Maharashtra", new BigDecimal("18.993810"), new BigDecimal("72.854669"), "OSM_NOMINATIM");

    static WarehouseLocation pending(String code) { WarehouseLocation w = new WarehouseLocation(); w.setWarehouseId(UUID.randomUUID()); w.setWarehouseCode(code); return w; }
    static WarehouseLocationRequest req(String state, String status) {
        return new WarehouseLocationRequest("Test warehouse", "Test address line", "Mumbai", state, "400001", null, null, 1, LocalTime.of(15, 0), status);
    }
    void existing(WarehouseLocation w) { when(warehouses.findByWarehouseCode(w.getWarehouseCode())).thenReturn(Optional.of(w)); }

    @Test void verifiedLocationBecomesActiveWithThePincodeCentre() {
        existing(pending("WH-MUM-01"));
        when(pincodes.lookup("400001")).thenReturn(P400001);
        when(warehouses.saveAndFlush(any())).thenAnswer(a -> a.getArgument(0));
        var r = svc.upsert(admin, "wh-mum-01", req("Maharashtra", "ACTIVE"));
        verify(down).require(admin.userId(), "ADMIN", "MANAGE_PLATFORM_CONFIG");
        var v = r.warehouse();
        assertEquals("ACTIVE", v.activeStatus()); assertTrue(v.locationComplete());
        assertEquals(new BigDecimal("18.993810"), v.latitude()); assertEquals("PINCODE_CENTROID", v.coordinateSource());
        assertEquals(Instant.parse("2026-12-17T08:00:00Z"), v.locationVerifiedAt());
        assertEquals(LocalTime.of(15, 0), v.cutoffTime());
        assertTrue(r.validation().valid());
        verifyNoInteractions(items);   // stock records are never touched
    }

    @Test void invalidLocationIsNotActivatedAndNothingIsSaved() {
        WarehouseLocation w = pending("WH-MUM-01"); existing(w);
        when(pincodes.lookup("400001")).thenReturn(P400001);
        ApiException e = assertThrows(ApiException.class, () -> svc.upsert(admin, "WH-MUM-01", req("Karnataka", "ACTIVE")));
        assertEquals(422, e.status().value()); assertEquals("WAREHOUSE_LOCATION_INVALID", e.code());
        assertTrue(e.fieldErrors().containsKey("state"));
        verify(warehouses, never()).saveAndFlush(any());
        assertEquals("PENDING_LOCATION", w.getActiveStatus()); assertNull(w.getPincode());
    }

    @Test void unknownPincodeCannotBeActivated() {
        existing(pending("MAIN"));
        when(pincodes.lookup("400001")).thenReturn(new PincodeCheck("400001", "NOT_FOUND", null, null, null, null, null, null));
        ApiException e = assertThrows(ApiException.class, () -> svc.upsert(admin, "MAIN", req("Maharashtra", "ACTIVE")));
        assertEquals("WAREHOUSE_LOCATION_INVALID", e.code()); assertTrue(e.fieldErrors().get("pincode").contains("not found"));
        verify(warehouses, never()).saveAndFlush(any());
    }

    @Test void incompleteLocationCannotBeActivatedButCanBeSavedAsADraft() {
        WarehouseLocation w = pending("WH-DEL-01"); existing(w);
        var partial = new WarehouseLocationRequest("Test warehouse", null, null, null, "110001", null, null, null, null, "ACTIVE");
        when(pincodes.lookup("110001")).thenReturn(new PincodeCheck("110001", "FOUND", "New Delhi", "New Delhi", "Delhi", new BigDecimal("28.628982"), new BigDecimal("77.219272"), "OSM_NOMINATIM"));
        ApiException e = assertThrows(ApiException.class, () -> svc.upsert(admin, "WH-DEL-01", partial));
        assertEquals(java.util.Set.of("city", "state"), e.fieldErrors().keySet());

        when(warehouses.saveAndFlush(any())).thenAnswer(a -> a.getArgument(0));
        var draft = new WarehouseLocationRequest("Test warehouse", null, null, null, "110001", null, null, null, null, "PENDING_LOCATION");
        var r = svc.upsert(admin, "WH-DEL-01", draft);
        assertEquals("PENDING_LOCATION", r.warehouse().activeStatus()); assertFalse(r.warehouse().locationComplete());
        assertNull(r.warehouse().locationVerifiedAt()); assertNull(r.warehouse().coordinateSource());
        assertFalse(r.validation().valid());   // the report says what is still missing
    }

    @Test void pincodeOnlyActivationStoresPincodePrecision() {
        WarehouseLocation w = pending("WH-MUM-01"); existing(w);
        when(pincodes.lookup("400006")).thenReturn(new PincodeCheck("400006", "FOUND", "D Ward", "Mumbai City District", "Maharashtra", new BigDecimal("18.953386"), new BigDecimal("72.799673"), "OSM_NOMINATIM"));
        when(warehouses.saveAndFlush(any())).thenAnswer(a -> a.getArgument(0));
        var r = svc.upsert(admin, "WH-MUM-01", new WarehouseLocationRequest(null, null, "Mumbai", "Maharashtra", "400006", null, null, 1, null, "ACTIVE"));
        assertEquals("ACTIVE", r.warehouse().activeStatus()); assertTrue(r.warehouse().locationComplete());
        assertEquals("PINCODE", r.warehouse().locationPrecision()); assertEquals("PINCODE_CENTROID", r.warehouse().coordinateSource());
        assertEquals(new BigDecimal("18.953386"), r.warehouse().latitude());
        assertNull(r.warehouse().warehouseName()); assertNull(r.warehouse().address());
        verifyNoInteractions(items);   // stock is never touched
    }

    @Test void aCompleteDraftIsNotActivatedAutomatically() {
        existing(pending("WH-MUM-01"));
        when(pincodes.lookup("400001")).thenReturn(P400001);
        when(warehouses.saveAndFlush(any())).thenAnswer(a -> a.getArgument(0));
        var r = svc.upsert(admin, "WH-MUM-01", req("Maharashtra", "PENDING_LOCATION"));
        assertTrue(r.validation().valid());
        assertEquals("PENDING_LOCATION", r.warehouse().activeStatus());
        assertNull(r.warehouse().latitude()); assertNull(r.warehouse().locationVerifiedAt());
    }

    @Test void directoryOutageSavesNothingAndSays503() {
        existing(pending("WH-MUM-01"));
        when(pincodes.lookup("400001")).thenReturn(new PincodeCheck("400001", "UNAVAILABLE", null, null, null, null, null, null));
        ApiException e = assertThrows(ApiException.class, () -> svc.upsert(admin, "WH-MUM-01", req("Maharashtra", "ACTIVE")));
        assertEquals(503, e.status().value()); assertEquals("LOCATION_VERIFICATION_UNAVAILABLE", e.code());
        verify(warehouses, never()).saveAndFlush(any());
    }

    @Test void inactiveAlsoNeedsAVerifiedLocation() {
        existing(pending("MAIN"));
        when(pincodes.lookup("400001")).thenReturn(P400001);
        assertThrows(ApiException.class, () -> svc.upsert(admin, "MAIN", req("Gujarat", "INACTIVE")));
        verify(warehouses, never()).saveAndFlush(any());
    }

    @Test void editingAnActiveWarehouseIntoADraftClearsItsVerification() {
        WarehouseLocation w = pending("WH-MUM-01"); w.setActiveStatus("ACTIVE"); w.setLatitude(new BigDecimal("18.99")); w.setLongitude(new BigDecimal("72.85"));
        w.setCoordinateSource("PINCODE_CENTROID"); w.setLocationVerifiedAt(Instant.EPOCH); existing(w);
        when(pincodes.lookup("400001")).thenReturn(P400001);
        when(warehouses.saveAndFlush(any())).thenAnswer(a -> a.getArgument(0));
        svc.upsert(admin, "WH-MUM-01", req("Maharashtra", "PENDING_LOCATION"));
        ArgumentCaptor<WarehouseLocation> saved = ArgumentCaptor.forClass(WarehouseLocation.class);
        verify(warehouses).saveAndFlush(saved.capture());
        assertEquals("PENDING_LOCATION", saved.getValue().getActiveStatus()); assertNull(saved.getValue().getLocationVerifiedAt()); assertFalse(saved.getValue().hasLocation());
    }

    @Test void unknownWarehouseCodeIs404() {
        when(warehouses.findByWarehouseCode("WH-XYZ")).thenReturn(Optional.empty());
        ApiException e = assertThrows(ApiException.class, () -> svc.upsert(admin, "WH-XYZ", req("Maharashtra", "ACTIVE")));
        assertEquals("WAREHOUSE_NOT_FOUND", e.code());
        verify(warehouses, never()).saveAndFlush(any());
    }

    @Test void validateIsADryRun() {
        existing(pending("WH-MUM-01"));
        when(pincodes.lookup("400001")).thenReturn(P400001);
        var r = svc.validate(admin, "WH-MUM-01", req("Maharashtra", "ACTIVE"));
        assertTrue(r.valid()); assertEquals("PINCODE_CENTROID", r.coordinateSource());
        verify(warehouses, never()).saveAndFlush(any()); verifyNoInteractions(items);
    }

    @Test void upsertIsRefusedWithoutPermission() {
        doThrow(ApiException.forbidden("PERMISSION_DENIED", "no")).when(down).require(any(), any(), eq("MANAGE_PLATFORM_CONFIG"));
        assertThrows(ApiException.class, () -> svc.upsert(admin, "MAIN", req("Maharashtra", "ACTIVE")));
        assertThrows(ApiException.class, () -> svc.validate(admin, "MAIN", req("Maharashtra", "ACTIVE")));
        verify(warehouses, never()).saveAndFlush(any()); verifyNoInteractions(pincodes);
    }

    @Test void rejectsBadWarehouseCodes() { assertThrows(ApiException.class, () -> WarehouseLocationService.normalise("WH 01; drop")); }

    @Test void coordinatesMustComeAsAPair() {
        assertFalse(new WarehouseLocationRequest("N", "Address", "C", "S", "400001", new BigDecimal("18.9"), null, 1, null, "ACTIVE").isCoordinatePair());
        assertTrue(new WarehouseLocationRequest("N", "Address", "C", "S", "400001", null, null, 1, null, "ACTIVE").isCoordinatePair());
    }
}
