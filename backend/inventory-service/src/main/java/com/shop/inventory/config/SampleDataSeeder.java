package com.shop.inventory.config;

import com.shop.inventory.domain.Entities.*;
import com.shop.inventory.domain.repo.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Opening stock for the sample SELL001 catalogue (PRD001..PRD006). Idempotent. */
@Component
public class SampleDataSeeder implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SampleDataSeeder.class);
    private final ItemRepository items; private final MovementRepository movements; private final AppProps props; private final WarehouseLocationRepository warehouses;
    public SampleDataSeeder(ItemRepository items, MovementRepository movements, AppProps props, WarehouseLocationRepository warehouses) { this.items = items; this.movements = movements; this.props = props; this.warehouses = warehouses; }

    private static final UUID SELL001 = UUID.fromString("00000000-0000-0000-0011-000000000001");
    private static final Object[][] DATA = {
            {1, "NOVA-X-128-BLK", "WH-MUM-01", 50, 5}, {1, "NOVA-X-256-BLU", "WH-MUM-01", 30, 5}, {2, "AERO-15-I5", "WH-MUM-01", 12, 3}, {2, "AERO-15-I7", "WH-DEL-01", 3, 3},
            {3, "PULSE-BUDS-WHT", "WH-DEL-01", 200, 20}, {4, "TSHIRT-M-RED", "WH-DEL-01", 120, 15}, {4, "TSHIRT-L-RED", "WH-DEL-01", 0, 15}, {5, "COOK-SET-5", "WH-MUM-01", 40, 5}, {6, "NOVA-LITE-64", "WH-MUM-01", 25, 5}};

    @Override
    public void run(ApplicationArguments args) {
        if (!props.seedEnabled() || items.count() > 0) return;
        for (Object[] d : DATA) {
            Item i = new Item(); i.setId(UUID.nameUUIDFromBytes(("item-" + d[1]).getBytes())); i.setSellerId(SELL001); i.setProductId(String.format("00000000-0000-0000-0012-%012d", (Integer) d[0]));
            warehouses.registerIfAbsent((String) d[2]);   // code only: a location is entered by an administrator, never invented
            i.setSku((String) d[1]); i.setWarehouseCode((String) d[2]); i.setQuantityOnHand((Integer) d[3]); i.setLowStockThreshold((Integer) d[4]); items.save(i);
            if ((Integer) d[3] > 0) { Movement m = new Movement(); m.setId(UUID.randomUUID()); m.setItemId(i.getId()); m.setMovementType("RECEIPT"); m.setQuantity((Integer) d[3]); m.setReference("Opening stock"); movements.save(m); }
        }
        log.info("Seeded opening stock for {} SKUs", DATA.length);
    }
}
