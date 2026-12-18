package com.shop.shipping.delivery.geo;

import java.math.BigDecimal;

/** WGS-84 coordinate in decimal degrees. */
public record GeoPoint(double latitude, double longitude) {
    // India incl. Andaman & Nicobar and Lakshadweep, matching the CHECK constraints in both databases
    public static final double MIN_LAT = 6.0, MAX_LAT = 37.5, MIN_LON = 68.0, MAX_LON = 97.5;

    public GeoPoint {
        if (Double.isNaN(latitude) || latitude < -90 || latitude > 90) throw new IllegalArgumentException("latitude out of range: " + latitude);
        if (Double.isNaN(longitude) || longitude < -180 || longitude > 180) throw new IllegalArgumentException("longitude out of range: " + longitude);
    }

    public static GeoPoint of(BigDecimal lat, BigDecimal lon) { return lat == null || lon == null ? null : new GeoPoint(lat.doubleValue(), lon.doubleValue()); }

    public boolean withinIndia() { return latitude >= MIN_LAT && latitude <= MAX_LAT && longitude >= MIN_LON && longitude <= MAX_LON; }
}
