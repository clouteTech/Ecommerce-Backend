-- ============================================================================
-- inventory_db: verify warehouse locations after updating them through
--   PUT /api/admin/inventory/warehouse-locations/{code}
-- Read-only. Run with:  psql -d inventory_db -f warehouse_location_verification.sql
-- Locations are changed only through the API: it checks the pincode against the
-- India pincode directory before activating, and the database rejects an ACTIVE
-- or INACTIVE row without verified coordinates (constraint chk_wh_verified_location).
-- ============================================================================

-- 1. Migrations applied (expect versions 1, 2 and 3 with success = true)
SELECT version, description, success, installed_on FROM flyway_schema_history ORDER BY installed_rank;

-- 2. Current state of every warehouse
SELECT warehouse_code, active_status, warehouse_name, address, city, state, pincode,
       latitude, longitude, coordinate_source, location_precision, processing_days, cutoff_time,
       location_verified_at, location_verified_by, updated_at, version
FROM warehouse_locations
ORDER BY warehouse_code;

-- 3. Rule check: every ACTIVE/INACTIVE warehouse is complete and verified (expect 0 rows)
SELECT warehouse_code, active_status
FROM warehouse_locations
WHERE active_status <> 'PENDING_LOCATION'
  AND (city IS NULL OR state IS NULL OR pincode IS NULL
       OR latitude IS NULL OR longitude IS NULL OR coordinate_source IS NULL OR location_precision IS NULL OR location_verified_at IS NULL);

-- 4. Rule check: pincode format and India bounding box (expect 0 rows)
SELECT warehouse_code, pincode, latitude, longitude
FROM warehouse_locations
WHERE (pincode IS NOT NULL AND pincode !~ '^[1-9][0-9]{5}$')
   OR (latitude IS NOT NULL AND (latitude NOT BETWEEN 6 AND 37.5 OR longitude NOT BETWEEN 68 AND 97.5));

-- 5. Warehouses still waiting for a location (excluded from delivery estimates)
SELECT warehouse_code,
       CASE WHEN pincode IS NULL THEN 'no pincode'
            WHEN city IS NULL OR state IS NULL THEN 'city or state missing'
            ELSE 'draft saved, not activated' END AS what_is_missing
FROM warehouse_locations
WHERE active_status = 'PENDING_LOCATION'
ORDER BY warehouse_code;

-- 6. Every stock location has a warehouse row (expect 0 rows)
SELECT DISTINCT i.warehouse_code
FROM inventory_items i LEFT JOIN warehouse_locations w ON w.warehouse_code = i.warehouse_code
WHERE w.warehouse_id IS NULL;

-- 7. Stock records unchanged: run BEFORE and AFTER updating locations; both fingerprints must be identical.
--    (Covers stock quantities and warehouse codes; reservations and checkouts by customers will change
--    quantity_reserved, so compare when no checkout is in progress, or use query 8.)
SELECT COUNT(*) AS item_rows,
       md5(string_agg(concat_ws('|', id, seller_id, product_id, sku, warehouse_code,
                                quantity_on_hand, quantity_reserved, low_stock_threshold), ';' ORDER BY id)) AS items_fingerprint
FROM inventory_items;

-- 8. Stock per warehouse with its location status (available = on hand - reserved)
SELECT i.warehouse_code, w.active_status, COUNT(*) AS skus,
       SUM(i.quantity_on_hand) AS on_hand, SUM(i.quantity_reserved) AS reserved,
       SUM(GREATEST(i.quantity_on_hand - i.quantity_reserved, 0)) AS available
FROM inventory_items i LEFT JOIN warehouse_locations w ON w.warehouse_code = i.warehouse_code
GROUP BY i.warehouse_code, w.active_status
ORDER BY i.warehouse_code;

-- 9. Straight-line distance from each verified warehouse to a customer pincode's centre
--    (replace 560001; the pincode's coordinates are in shipping_db.pincode_directory, so copy them here)
WITH customer(lat, lon) AS (VALUES (12.979704::numeric, 77.594695::numeric))   -- 560001, Bengaluru
SELECT w.warehouse_code, w.city, w.pincode,
       ROUND((2 * 6371.0088 * ASIN(SQRT(
         POWER(SIN(RADIANS(c.lat - w.latitude) / 2), 2) +
         COS(RADIANS(w.latitude)) * COS(RADIANS(c.lat)) *
         POWER(SIN(RADIANS(c.lon - w.longitude) / 2), 2))))::numeric, 1) AS distance_km
FROM warehouse_locations w CROSS JOIN customer c
WHERE w.active_status = 'ACTIVE'
ORDER BY distance_km;
