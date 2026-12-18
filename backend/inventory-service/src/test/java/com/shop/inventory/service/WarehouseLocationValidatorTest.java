package com.shop.inventory.service;

import com.shop.inventory.api.dto.WarehouseDtos.LocationValidation;
import com.shop.inventory.api.dto.WarehouseDtos.PincodeCheck;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Directory entries below are the real ones seeded by shipping-service V3 (OpenStreetMap Nominatim, fetched 2026-12-17).
 * Names and addresses in requests are test placeholders, not warehouse data.
 */
class WarehouseLocationValidatorTest {
    final WarehouseLocationValidator v = new WarehouseLocationValidator(25);

    static final PincodeCheck P400001 = new PincodeCheck("400001", "FOUND", "F/S Ward", "Mumbai City District", "Maharashtra", new BigDecimal("18.993810"), new BigDecimal("72.854669"), "OSM_NOMINATIM");
    static final PincodeCheck P110001 = new PincodeCheck("110001", "FOUND", "New Delhi", "New Delhi", "Delhi", new BigDecimal("28.628982"), new BigDecimal("77.219272"), "OSM_NOMINATIM");
    static final PincodeCheck P560001 = new PincodeCheck("560001", "FOUND", "Sampangirama Nagar", "Bengaluru Urban", "Karnataka", new BigDecimal("12.979704"), new BigDecimal("77.594695"), "OSM_NOMINATIM");
    static final PincodeCheck P122001 = new PincodeCheck("122001", "FOUND", "Sector 12A", "Gurgaon", "Haryana", new BigDecimal("28.466899"), new BigDecimal("77.034761"), "OSM_NOMINATIM");

    static WarehouseLocationRequest req(String city, String state, String pin, String lat, String lon) {
        return new WarehouseLocationRequest("Test warehouse", "Test address line", city, state, pin,
                lat == null ? null : new BigDecimal(lat), lon == null ? null : new BigDecimal(lon), 1, LocalTime.of(14, 0), "ACTIVE");
    }

    @Test void completeLocationWithoutCoordinatesUsesThePincodeCentre() {
        LocationValidation r = v.validate(req("Mumbai", "Maharashtra", "400001", null, null), P400001);
        assertTrue(r.valid(), r.errors().toString());
        assertEquals(new BigDecimal("18.993810"), r.latitude());
        assertEquals(new BigDecimal("72.854669"), r.longitude());
        assertEquals("PINCODE_CENTROID", r.coordinateSource());
        assertEquals("ADDRESS", r.locationPrecision());   // street address known, point is still the pincode centre
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("approximate")));
    }

    static final PincodeCheck P400006 = new PincodeCheck("400006", "FOUND", "D Ward", "Mumbai City District", "Maharashtra", new BigDecimal("18.953386"), new BigDecimal("72.799673"), "OSM_NOMINATIM");
    static final PincodeCheck P110007 = new PincodeCheck("110007", "FOUND", "North Campus", "North Delhi", "Delhi", new BigDecimal("28.684005"), new BigDecimal("77.205679"), "OSM_NOMINATIM");

    static WarehouseLocationRequest pincodeOnly(String city, String state, String pin, String lat, String lon) {
        return new WarehouseLocationRequest(null, null, city, state, pin, lat == null ? null : new BigDecimal(lat), lon == null ? null : new BigDecimal(lon), 1, LocalTime.of(14, 0), "ACTIVE");
    }

    @Test void pincodeOnlyLocationIsValidAndMarkedAsPincodePrecision() {
        LocationValidation r = v.validate(pincodeOnly("Mumbai", "Maharashtra", "400006", null, null), P400006);
        assertTrue(r.valid(), r.errors().toString());
        assertEquals(new BigDecimal("18.953386"), r.latitude());
        assertEquals("PINCODE_CENTROID", r.coordinateSource());
        assertEquals("PINCODE", r.locationPrecision());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("pincode-level only")));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("No warehouse name")));
    }

    @Test void delhiCityMatchesNorthDelhiDistrict() {
        LocationValidation r = v.validate(pincodeOnly("Delhi", "Delhi", "110007", null, null), P110007);
        assertTrue(r.valid(), r.errors().toString());
        assertEquals("PINCODE", r.locationPrecision());
        assertTrue(r.warnings().stream().noneMatch(w -> w.startsWith("City ")));
    }

    @Test void pincodeOnlyStillNeedsTheMatchingState() {
        LocationValidation r = v.validate(pincodeOnly("Mumbai", "Gujarat", "400006", null, null), P400006);
        assertFalse(r.valid()); assertNull(r.locationPrecision());
        assertTrue(r.errors().get("state").contains("Maharashtra"));
    }

    @Test void ownCoordinatesGiveCoordinatesPrecisionEvenWithoutAddress() {
        LocationValidation r = v.validate(pincodeOnly("Mumbai", "Maharashtra", "400006", "18.955000", "72.805000"), P400006);
        assertTrue(r.valid(), r.errors().toString());
        assertEquals("ADMIN_SUPPLIED", r.coordinateSource()); assertEquals("COORDINATES", r.locationPrecision());
    }

    @Test void suppliedCoordinatesNearThePincodeAreKept() {
        // ~2.6 km from the 400001 centre
        LocationValidation r = v.validate(req("Mumbai", "Maharashtra", "400001", "18.970000", "72.850000"), P400001);
        assertTrue(r.valid(), r.errors().toString());
        assertEquals("ADMIN_SUPPLIED", r.coordinateSource());
        assertEquals(new BigDecimal("18.970000"), r.latitude());
        assertTrue(r.distanceFromPincodeCentreKm() < 5);
    }

    @Test void coordinatesFarFromThePincodeAreRejected() {
        // Bengaluru's coordinates given with a Mumbai pincode: ~839 km apart
        LocationValidation r = v.validate(req("Mumbai", "Maharashtra", "400001", "12.979704", "77.594695"), P400001);
        assertFalse(r.valid());
        assertTrue(r.errors().get("latitude").contains("km from the centre of pincode 400001"));
        assertEquals(838.8, r.distanceFromPincodeCentreKm(), 0.5);
        assertNull(r.latitude()); assertNull(r.coordinateSource());
    }

    @Test void distanceLimitIsConfigurable() {
        WarehouseLocationValidator strict = new WarehouseLocationValidator(1);
        assertFalse(strict.validate(req("Mumbai", "Maharashtra", "400001", "18.970000", "72.850000"), P400001).valid());   // 2.6 km > 1 km
        assertThrows(IllegalArgumentException.class, () -> new WarehouseLocationValidator(0));
    }

    @Test void stateMustBeThePincodesState() {
        LocationValidation r = v.validate(req("Mumbai", "Karnataka", "400001", null, null), P400001);
        assertFalse(r.valid());
        assertEquals("'Karnataka' does not match pincode 400001, which is in Maharashtra", r.errors().get("state"));
    }

    @ParameterizedTest
    @CsvSource({"NCT of Delhi", "Delhi", "DELHI", "New Delhi", "National Capital Territory of Delhi"})
    void stateSpellingVariantsAreAccepted(String state) {
        assertTrue(v.validate(req("New Delhi", state, "110001", null, null), P110001).valid());
    }

    @Test void oldStateNamesMapToCurrentOnes() {
        assertEquals(WarehouseLocationValidator.normState("Odisha"), WarehouseLocationValidator.normState("Orissa"));
        assertEquals(WarehouseLocationValidator.normState("Puducherry"), WarehouseLocationValidator.normState("Pondicherry"));
        assertEquals(WarehouseLocationValidator.normState("Jammu and Kashmir"), WarehouseLocationValidator.normState("Jammu & Kashmir"));
        assertNotEquals(WarehouseLocationValidator.normState("Maharashtra"), WarehouseLocationValidator.normState("Karnataka"));
    }

    @ParameterizedTest
    @CsvSource({"Bangalore", "Bengaluru", "BENGALURU"})
    void renamedCitiesMatchTheDistrict(String city) {
        LocationValidation r = v.validate(req(city, "Karnataka", "560001", null, null), P560001);
        assertTrue(r.valid());
        assertTrue(r.warnings().stream().noneMatch(w -> w.startsWith("City")), r.warnings().toString());
    }

    @Test void gurugramMatchesTheDirectorysGurgaon() {
        assertTrue(v.validate(req("Gurugram", "Haryana", "122001", null, null), P122001).warnings().stream().noneMatch(w -> w.startsWith("City")));
    }

    @Test void cityMismatchIsAWarningNotAnError() {
        LocationValidation r = v.validate(req("Pune", "Maharashtra", "400001", null, null), P400001);
        assertTrue(r.valid());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("City 'Pune'")));
    }

    @Test void unknownPincodeIsRejected() {
        LocationValidation r = v.validate(req("Mumbai", "Maharashtra", "999999", null, null), new PincodeCheck("999999", "NOT_FOUND", null, null, null, null, null, null));
        assertFalse(r.valid());
        assertEquals("pincode 999999 was not found in the India pincode directory", r.errors().get("pincode"));
    }

    @Test void badPincodeFormatIsRejected() {
        LocationValidation r = v.validate(req("Mumbai", "Maharashtra", "012345", null, null), new PincodeCheck("012345", "INVALID_FORMAT", null, null, null, null, null, null));
        assertFalse(r.valid());
        assertTrue(r.errors().get("pincode").contains("6-digit"));
    }

    @Test void directoryOutageIsNeverTreatedAsValid() {
        LocationValidation r = v.validate(req("Mumbai", "Maharashtra", "400001", null, null), new PincodeCheck("400001", "UNAVAILABLE", null, null, null, null, null, null));
        assertFalse(r.valid());
        assertTrue(r.errors().get("pincode").contains("could not be verified"));
    }

    @Test void everyMissingFieldIsReported() {
        var empty = new WarehouseLocationRequest(null, " ", null, null, null, null, null, null, null, "ACTIVE");
        LocationValidation r = v.validate(empty, null);
        assertFalse(r.valid());
        assertEquals(java.util.Set.of("city", "state", "pincode"), r.errors().keySet());   // name and address are optional
    }

    @Test void foundPincodeWithoutCoordinatesCannotActivate() {
        var noPoint = new PincodeCheck("400001", "FOUND", "F/S Ward", "Mumbai City District", "Maharashtra", null, null, "MANUAL");
        assertFalse(v.validate(req("Mumbai", "Maharashtra", "400001", null, null), noPoint).valid());
    }

    @Test void haversineMatchesKnownDistances() {
        assertEquals(838.8, WarehouseLocationValidator.haversineKm(18.993810, 72.854669, 12.979704, 77.594695), 0.1);   // 400001 -> 560001
        assertEquals(25.5, WarehouseLocationValidator.haversineKm(28.628982, 77.219272, 28.466899, 77.034761), 0.1);    // 110001 -> 122001
        assertEquals(0.0, WarehouseLocationValidator.haversineKm(18.99, 72.85, 18.99, 72.85), 1e-9);
    }
}
