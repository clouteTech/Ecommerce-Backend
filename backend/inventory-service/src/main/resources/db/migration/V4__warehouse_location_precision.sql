-- inventory-service V4: pincode-level warehouse activation and location precision.
--
-- A warehouse may now be ACTIVE when only its city, state and a verified pincode are known; the
-- warehouse name and street address become optional. To keep that honest, every verified location
-- records how precise it is:
--   PINCODE     - no street address; coordinates are the pincode centre (approximate)
--   ADDRESS     - street address known; coordinates are still the pincode centre (approximate)
--   COORDINATES - administrator-supplied coordinates, checked against the pincode centre
--
-- Data: no inventory_items, inventory_reservations or inventory_movements rows are touched.
-- Verified warehouse_locations rows get a precision derived from what they already hold
-- (on 2026-12-17 only MAIN: street address + pincode centre -> ADDRESS). Nothing else changes.
--
-- Rollback (manual, only if V4 must be undone; first set any ACTIVE/INACTIVE row lacking a name or
-- address back to PENDING_LOCATION, or the restored V3 constraint will fail):
--   ALTER TABLE warehouse_locations DROP CONSTRAINT chk_wh_verified_location;
--   ALTER TABLE warehouse_locations DROP CONSTRAINT chk_wh_precision_consistent;
--   ALTER TABLE warehouse_locations DROP COLUMN location_precision;
--   ALTER TABLE warehouse_locations ADD CONSTRAINT chk_wh_verified_location CHECK (active_status = 'PENDING_LOCATION'
--       OR (warehouse_name IS NOT NULL AND address IS NOT NULL AND city IS NOT NULL AND state IS NOT NULL AND pincode IS NOT NULL
--           AND latitude IS NOT NULL AND longitude IS NOT NULL AND coordinate_source IS NOT NULL AND location_verified_at IS NOT NULL));
--   DELETE FROM flyway_schema_history WHERE version = '4';

ALTER TABLE warehouse_locations
    ADD COLUMN location_precision VARCHAR(20)
        CONSTRAINT chk_wh_location_precision CHECK (location_precision IN ('PINCODE', 'ADDRESS', 'COORDINATES'));

COMMENT ON COLUMN warehouse_locations.location_precision IS
    'PINCODE: only the pincode is known, coordinates are its centre; ADDRESS: street address known, coordinates are the pincode centre; COORDINATES: administrator-supplied coordinates verified against the pincode. NULL while unverified';

UPDATE warehouse_locations
   SET location_precision = CASE WHEN coordinate_source = 'ADMIN_SUPPLIED' THEN 'COORDINATES'
                                 WHEN address IS NOT NULL THEN 'ADDRESS'
                                 ELSE 'PINCODE' END
 WHERE coordinate_source IS NOT NULL AND location_verified_at IS NOT NULL;

-- precision must agree with where the coordinates came from and with the address being present
ALTER TABLE warehouse_locations ADD CONSTRAINT chk_wh_precision_consistent CHECK (
    location_precision IS NULL
    OR (location_precision = 'COORDINATES' AND coordinate_source = 'ADMIN_SUPPLIED')
    OR (location_precision = 'ADDRESS' AND coordinate_source = 'PINCODE_CENTROID' AND address IS NOT NULL)
    OR (location_precision = 'PINCODE' AND coordinate_source = 'PINCODE_CENTROID' AND address IS NULL));

ALTER TABLE warehouse_locations DROP CONSTRAINT chk_wh_verified_location;

ALTER TABLE warehouse_locations ADD CONSTRAINT chk_wh_verified_location CHECK (
    active_status = 'PENDING_LOCATION'
    OR (city IS NOT NULL AND state IS NOT NULL AND pincode IS NOT NULL
        AND latitude IS NOT NULL AND longitude IS NOT NULL
        AND coordinate_source IS NOT NULL AND location_precision IS NOT NULL AND location_verified_at IS NOT NULL));
