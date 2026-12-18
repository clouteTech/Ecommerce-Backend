-- ============================================================================
-- Validation queries for the delivery-estimation feature.
-- Run each block against the database named in its header.
-- ============================================================================

-- ---------------- inventory_db ----------------
-- 1. Migration applied
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;

-- 2. Every warehouse code used by stock has a location row (expect 0 rows)
SELECT DISTINCT i.warehouse_code
FROM inventory_items i LEFT JOIN warehouse_locations w ON w.warehouse_code = i.warehouse_code
WHERE w.warehouse_id IS NULL;

-- 3. Warehouses that cannot be used for estimates yet (see also warehouse_location_verification.sql)
SELECT warehouse_code, active_status, pincode, latitude, longitude, coordinate_source, location_verified_at
FROM warehouse_locations
WHERE active_status <> 'ACTIVE' OR pincode IS NULL
ORDER BY warehouse_code;

-- 4. Available stock per SKU and warehouse (available = on hand - reserved; the threshold is not stock)
SELECT i.sku, i.warehouse_code, w.city, w.active_status,
       i.quantity_on_hand, i.quantity_reserved,
       GREATEST(i.quantity_on_hand - i.quantity_reserved, 0) AS available,
       i.low_stock_threshold
FROM inventory_items i LEFT JOIN warehouse_locations w ON w.warehouse_code = i.warehouse_code
ORDER BY i.sku, i.warehouse_code;

-- 5. Reservations never exceed stock (expect 0 rows)
SELECT sku, warehouse_code, quantity_on_hand, quantity_reserved
FROM inventory_items WHERE quantity_reserved > quantity_on_hand OR quantity_reserved < 0;

-- ---------------- shipping_db ----------------
-- 6. Migration applied (expect V3 delivery estimation)
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;

-- 7. Distance bands: contiguous from 0, last band open-ended
SELECT shipping_method, min_km, max_km, min_days, max_days,
       LAG(max_km) OVER (PARTITION BY shipping_method ORDER BY min_km) AS previous_max
FROM delivery_estimation_rules WHERE active ORDER BY shipping_method, min_km;

-- 8. Upcoming holidays
SELECT holiday_date, name, COALESCE(state, 'national') AS scope
FROM delivery_holiday_calendar WHERE active AND holiday_date >= CURRENT_DATE ORDER BY holiday_date;

-- 9. Serviceable prefixes and pincodes in the directory
SELECT s.pincode_prefix, s.serviceable, s.cod_available, s.express_available,
       COUNT(d.id) FILTER (WHERE d.lookup_status = 'FOUND') AS known_pincodes
FROM pincode_serviceability s
LEFT JOIN pincode_directory d ON d.pincode LIKE s.pincode_prefix || '%'
GROUP BY s.pincode_prefix, s.serviceable, s.cod_available, s.express_available
ORDER BY s.pincode_prefix;

-- 10. Directory sanity: coordinates inside India's bounding box (expect 0 rows)
SELECT pincode, latitude, longitude FROM pincode_directory
WHERE lookup_status = 'FOUND'
  AND (latitude NOT BETWEEN 6 AND 37.5 OR longitude NOT BETWEEN 68 AND 97.5);

-- 11. Straight-line distance between two pincodes (Haversine, R = 6371.0088 km)
--     600001 -> 560001 should give about 290.3 km.
SELECT a.pincode AS origin, b.pincode AS destination,
       ROUND((2 * 6371.0088 * ASIN(SQRT(
         POWER(SIN(RADIANS(b.latitude - a.latitude) / 2), 2) +
         COS(RADIANS(a.latitude)) * COS(RADIANS(b.latitude)) *
         POWER(SIN(RADIANS(b.longitude - a.longitude) / 2), 2))))::numeric, 1) AS distance_km
FROM pincode_directory a, pincode_directory b
WHERE a.pincode = '600001' AND b.pincode = '560001';

-- 12. Delivery snapshots by status, and confirmed orders whose shipments lack the snapshot link
SELECT status, COUNT(*) FROM delivery_estimates GROUP BY status;
SELECT s.id, s.order_number, s.estimated_delivery
FROM shipments s JOIN delivery_estimates e ON e.order_id = s.order_id AND e.status = 'CONFIRMED'
WHERE s.delivery_estimate_id IS NULL;

-- 13. A confirmed order's promised window (snapshot does not change with later rule edits)
SELECT order_ref, pincode, estimated_delivery_start, estimated_delivery_end, split_shipment,
       snapshot -> 'shipments' AS packages
FROM delivery_estimates WHERE status = 'CONFIRMED' ORDER BY confirmed_at DESC LIMIT 10;
