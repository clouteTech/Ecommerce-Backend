package com.shop.inventory.service;

import com.shop.inventory.domain.Entities.Item;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Order in which warehouses are tried when reserving one SKU. */
class ReservationPreferenceTest {
    static Item at(String wh, int available) { Item i = new Item(); i.setId(UUID.randomUUID()); i.setSku("X"); i.setWarehouseCode(wh); i.setQuantityOnHand(available); return i; }
    static List<String> codes(List<Item> l) { return l.stream().map(Item::getWarehouseCode).toList(); }

    final List<Item> all = List.of(at("MAIN", 50), at("WH-DEL-01", 3), at("WH-MUM-01", 12));

    @Test void withoutPreferenceMostStockFirstAsBefore() { assertEquals(List.of("MAIN", "WH-MUM-01", "WH-DEL-01"), codes(InventoryService.candidates(all, null))); }

    @Test void nearestFirstThenEveryOtherWarehouseAsFallback() {
        assertEquals(List.of("WH-DEL-01", "WH-MUM-01", "MAIN"), codes(InventoryService.candidates(all, List.of("wh-del-01", "WH-MUM-01"))));
    }

    @Test void unknownPreferredCodesAreIgnored() { assertEquals(List.of("MAIN", "WH-MUM-01", "WH-DEL-01"), codes(InventoryService.candidates(all, List.of("WH-XYZ")))); }
}
