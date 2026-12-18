package com.shop.shipping.delivery.service;

import com.shop.shipping.delivery.geo.GeoPoint;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Great-circle ("as the crow flies") distance with the Haversine formula on a spherical Earth of mean radius 6371.0088 km (IUGG).
 * Road distance is longer; the transit bands are calibrated on this straight-line figure, which the response labels STRAIGHT_LINE.
 */
@Service
@ConditionalOnProperty(prefix = "app.delivery", name = "distance-provider", havingValue = "haversine", matchIfMissing = true)
public class HaversineDistanceCalculationService implements DistanceCalculationService {
    public static final double EARTH_MEAN_RADIUS_KM = 6371.0088;
    public static final String BASIS = "STRAIGHT_LINE";

    @Override
    public Distance distance(GeoPoint from, GeoPoint to) {
        if (from == null || to == null) throw new IllegalArgumentException("Both coordinates are required");
        return new Distance(BigDecimal.valueOf(haversineKm(from, to)).setScale(1, RoundingMode.HALF_UP), BASIS);
    }

    public static double haversineKm(GeoPoint a, GeoPoint b) {
        double phi1 = Math.toRadians(a.latitude()), phi2 = Math.toRadians(b.latitude());
        double dPhi = phi2 - phi1, dLambda = Math.toRadians(b.longitude() - a.longitude());
        double h = Math.sin(dPhi / 2) * Math.sin(dPhi / 2) + Math.cos(phi1) * Math.cos(phi2) * Math.sin(dLambda / 2) * Math.sin(dLambda / 2);
        return 2 * EARTH_MEAN_RADIUS_KM * Math.asin(Math.min(1.0, Math.sqrt(h)));
    }
}
