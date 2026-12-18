-- inventory-service V3: verified warehouse locations.
--
-- A warehouse may leave PENDING_LOCATION only when its pincode was found in the India pincode directory
-- (owned by shipping-service, read over its internal API), the state matches that pincode, and the
-- coordinates are either the pincode's centroid or administrator-supplied values close to it.
-- The database enforces the outcome so no code path can activate an unverified warehouse.
--
-- Data: no inventory_items, inventory_reservations or inventory_movements rows are touched.
-- warehouse_locations rows keep their values; a row that is ACTIVE/INACTIVE without verification
-- (none exist when this was written: all three codes are PENDING_LOCATION) returns to PENDING_LOCATION,
-- because the new constraint would otherwise reject it.
--
-- Rollback (manual, only if V3 must be undone):
--   ALTER TABLE warehouse_locations DROP CONSTRAINT chk_wh_verified_location;
--   ALTER TABLE warehouse_locations ADD CONSTRAINT chk_wh_active_has_location CHECK (active_status <> 'ACTIVE'
--       OR (warehouse_name IS NOT NULL AND address IS NOT NULL AND city IS NOT NULL AND state IS NOT NULL AND pincode IS NOT NULL));
--   ALTER TABLE warehouse_locations DROP COLUMN coordinate_source, DROP COLUMN location_verified_at, DROP COLUMN location_verified_by;
--   DELETE FROM flyway_schema_history WHERE version = '3';

ALTER TABLE warehouse_locations
    ADD COLUMN coordinate_source    VARCHAR(20)
        CONSTRAINT chk_wh_coordinate_source CHECK (coordinate_source IN ('PINCODE_CENTROID', 'ADMIN_SUPPLIED')),
    ADD COLUMN location_verified_at TIMESTAMPTZ,
    ADD COLUMN location_verified_by UUID;

COMMENT ON COLUMN warehouse_locations.coordinate_source IS 'PINCODE_CENTROID: centre of the pincode from the directory; ADMIN_SUPPLIED: entered by an administrator and checked against that centre';
COMMENT ON COLUMN warehouse_locations.location_verified_at IS 'When the pincode, state and coordinates were last verified; NULL while PENDING_LOCATION';
COMMENT ON COLUMN warehouse_locations.location_verified_by IS 'Administrator (identity user id) who saved the verified location';

UPDATE warehouse_locations
   SET active_status = 'PENDING_LOCATION', updated_at = now(), version = version + 1
 WHERE active_status <> 'PENDING_LOCATION';

ALTER TABLE warehouse_locations DROP CONSTRAINT chk_wh_active_has_location;

ALTER TABLE warehouse_locations ADD CONSTRAINT chk_wh_verified_location CHECK (
    active_status = 'PENDING_LOCATION'
    OR (warehouse_name IS NOT NULL AND address IS NOT NULL AND city IS NOT NULL AND state IS NOT NULL AND pincode IS NOT NULL
        AND latitude IS NOT NULL AND longitude IS NOT NULL
        AND coordinate_source IS NOT NULL AND location_verified_at IS NOT NULL));
