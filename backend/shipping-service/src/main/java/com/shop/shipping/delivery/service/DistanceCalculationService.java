package com.shop.shipping.delivery.service;

import com.shop.shipping.delivery.geo.GeoPoint;

import java.math.BigDecimal;

/**
 * Distance between a warehouse and a delivery location. The default implementation is straight-line (Haversine); a road-distance
 * implementation (e.g. a routing API) can replace it by implementing this interface and selecting it with app.delivery.distance-provider.
 */
public interface DistanceCalculationService {
    /** basis: STRAIGHT_LINE for great-circle distance, ROAD for a routed distance. */
    record Distance(BigDecimal km, String basis) {}

    Distance distance(GeoPoint from, GeoPoint to);
}
