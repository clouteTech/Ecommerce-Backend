package com.shop.shipping.delivery.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.LocalTime;
import java.time.ZoneId;

/**
 * Delivery-estimation settings (prefix app.delivery). Transit bands, holidays and serviceability are data (database tables, admin APIs);
 * only technical and calendar-policy settings live here.
 */
@ConfigurationProperties(prefix = "app.delivery")
public record DeliveryProperties(
        @DefaultValue("Asia/Kolkata") String zoneId,
        @DefaultValue("14:00") LocalTime defaultCutoff,
        /* Couriers deliver on Saturdays in India; set false to treat the whole weekend as non-working. Sundays are never business days. */
        @DefaultValue("true") boolean saturdayIsBusinessDay,
        /* A quote that never became an order is marked EXPIRED after this long. */
        @DefaultValue("24") int quoteExpiryHours,
        @DefaultValue("haversine") String distanceProvider,
        @DefaultValue Geocoding geocoding) {

    public ZoneId zone() { return ZoneId.of(zoneId); }

    /**
     * Pincode geocoding for pincodes not yet in pincode_directory. provider: nominatim | none.
     * Nominatim usage policy: at most 1 request per second, an identifying User-Agent, and results cached (pincode_directory is that cache).
     */
    public record Geocoding(
            @DefaultValue("nominatim") String provider,
            @DefaultValue("https://nominatim.openstreetmap.org") String baseUrl,
            @DefaultValue("shop-delivery-estimator/1.0") String userAgent,
            @DefaultValue("1100") long minIntervalMs,
            @DefaultValue("3000") long maxWaitMs,
            @DefaultValue("4000") int timeoutMs,
            @DefaultValue("7") int negativeCacheDays) {}
}
