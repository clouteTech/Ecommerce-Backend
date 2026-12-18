package com.shop.shipping.delivery;

import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.service.DistanceCalculationService.Distance;
import com.shop.shipping.delivery.service.HaversineDistanceCalculationService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

/** Coordinates are the OpenStreetMap pincode centroids seeded in V3; expected values computed independently. */
class HaversineDistanceCalculationServiceTest {
    static final GeoPoint CHENNAI_600001 = new GeoPoint(13.083950, 80.271857), BENGALURU_560001 = new GeoPoint(12.979704, 77.594695);
    static final GeoPoint MUMBAI_400001 = new GeoPoint(18.993810, 72.854669), DELHI_110001 = new GeoPoint(28.628982, 77.219272), GURUGRAM_122001 = new GeoPoint(28.466899, 77.034761);
    final HaversineDistanceCalculationService svc = new HaversineDistanceCalculationService();

    @Test void chennaiToBengaluruIsAbout290Km() {
        Distance d = svc.distance(CHENNAI_600001, BENGALURU_560001);
        assertEquals(new BigDecimal("290.3"), d.km());
        assertEquals("STRAIGHT_LINE", d.basis());
    }

    @Test void longAndShortDistances() {
        assertEquals(new BigDecimal("1159.4"), svc.distance(MUMBAI_400001, DELHI_110001).km());
        assertEquals(new BigDecimal("838.8"), svc.distance(MUMBAI_400001, BENGALURU_560001).km());
        assertEquals(new BigDecimal("25.5"), svc.distance(DELHI_110001, GURUGRAM_122001).km());
    }

    @Test void samePointIsZeroAndDistanceIsSymmetric() {
        assertEquals(0, svc.distance(CHENNAI_600001, CHENNAI_600001).km().signum());
        assertEquals(svc.distance(CHENNAI_600001, DELHI_110001).km(), svc.distance(DELHI_110001, CHENNAI_600001).km());
    }

    @Test void isNotDerivedFromPincodeDigits() {
        // 600001 - 560001 = 40000; the real distance has nothing to do with that difference
        assertTrue(svc.distance(CHENNAI_600001, BENGALURU_560001).km().compareTo(new BigDecimal("1000")) < 0);
    }

    @Test void rejectsMissingOrInvalidCoordinates() {
        assertThrows(IllegalArgumentException.class, () -> svc.distance(null, CHENNAI_600001));
        assertThrows(IllegalArgumentException.class, () -> new GeoPoint(95, 10));
        assertFalse(new GeoPoint(51.5, -0.12).withinIndia());
    }
}
