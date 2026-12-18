package com.shop.shipping.delivery.geo;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * app.delivery.geocoding.provider=none: no external calls. pincode_directory (loaded from the India Post directory import) is the only
 * dataset, so a pincode missing from it is treated as not found. Nothing is cached because there is nothing new to cache.
 */
@Component
@ConditionalOnProperty(prefix = "app.delivery.geocoding", name = "provider", havingValue = "none")
public class DirectoryOnlyGeocodingProvider implements GeocodingProvider {
    @Override public Optional<PincodeLocation> lookup(String pincode) { return Optional.empty(); }
    @Override public String sourceName() { return null; }
}
