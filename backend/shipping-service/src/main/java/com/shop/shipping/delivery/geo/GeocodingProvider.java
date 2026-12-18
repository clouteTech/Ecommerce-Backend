package com.shop.shipping.delivery.geo;

import java.util.Optional;

/**
 * Looks up the centroid of an Indian pincode in an external dataset. Implementations must return Optional.empty() only when the source
 * positively has no such pincode, and throw {@link GeocodingUnavailableException} when the answer is unknown (timeout, rate limit, outage),
 * so a provider failure is never mistaken for an invalid pincode.
 */
public interface GeocodingProvider {
    record PincodeLocation(String pincode, GeoPoint point, String placeName, String district, String state) {}

    Optional<PincodeLocation> lookup(String pincode);

    /** Value stored in pincode_directory.source; null means results (positive or negative) must not be cached. */
    String sourceName();

    class GeocodingUnavailableException extends RuntimeException {
        public GeocodingUnavailableException(String message, Throwable cause) { super(message, cause); }
        public GeocodingUnavailableException(String message) { super(message); }
    }
}
