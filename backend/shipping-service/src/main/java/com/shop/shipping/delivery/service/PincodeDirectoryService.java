package com.shop.shipping.delivery.service;

import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.config.DeliveryProperties;
import com.shop.shipping.delivery.domain.DeliveryEntities.PincodeDirectoryEntry;
import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.geo.GeocodingProvider;
import com.shop.shipping.delivery.geo.GeocodingProvider.GeocodingUnavailableException;
import com.shop.shipping.delivery.geo.GeocodingProvider.PincodeLocation;
import com.shop.shipping.delivery.repo.PincodeDirectoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Resolves a pincode to its location: first pincode_directory (India Post import, earlier lookups, seed), then the geocoder, whose answer is stored.
 * Three outcomes: FOUND (real pincode with coordinates), NOT_FOUND (well-formed but no such pincode), or HTTP 503 when the answer is unknown
 * because the geocoder is unavailable - a provider outage is never reported as an invalid pincode.
 */
@Service
public class PincodeDirectoryService {
    private static final Logger log = LoggerFactory.getLogger(PincodeDirectoryService.class);
    public static final Pattern FORMAT = Pattern.compile("^[1-9][0-9]{5}$");

    public record PincodeInfo(String pincode, boolean found, GeoPoint point, String placeName, String district, String state) {
        static PincodeInfo notFound(String p) { return new PincodeInfo(p, false, null, null, null, null); }
    }

    private final PincodeDirectoryRepository directory; private final GeocodingProvider geocoder; private final DeliveryProperties props; private final Clock clock;

    public PincodeDirectoryService(PincodeDirectoryRepository directory, GeocodingProvider geocoder, DeliveryProperties props, Clock clock) {
        this.directory = directory; this.geocoder = geocoder; this.props = props; this.clock = clock;
    }

    public static boolean wellFormed(String pincode) { return pincode != null && FORMAT.matcher(pincode).matches(); }

    public PincodeInfo resolve(String pincodeIn) {
        String pincode = pincodeIn == null ? "" : pincodeIn.trim();
        if (!wellFormed(pincode)) return PincodeInfo.notFound(pincode);
        Optional<PincodeDirectoryEntry> cached = directory.findByPincode(pincode);
        if (cached.isPresent() && cached.get().found()) return info(cached.get());
        boolean freshNegative = cached.isPresent() && cached.get().getFetchedAt().isAfter(Instant.now(clock).minus(Duration.ofDays(props.geocoding().negativeCacheDays())));
        if (freshNegative) return PincodeInfo.notFound(pincode);
        Optional<PincodeLocation> looked;
        try { looked = geocoder.lookup(pincode); }
        catch (GeocodingUnavailableException e) {
            if (cached.isPresent()) { log.warn("pincode.resolve.stale pincode={} reason={}", pincode, e.getMessage()); return PincodeInfo.notFound(pincode); }   // last known answer
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "PINCODE_LOOKUP_UNAVAILABLE", "We could not verify this pincode right now. Please try again shortly.");
        }
        store(pincode, cached.orElse(null), looked.orElse(null));
        return looked.map(l -> new PincodeInfo(pincode, true, l.point(), l.placeName(), l.district(), l.state())).orElseGet(() -> PincodeInfo.notFound(pincode));
    }

    /** Where the stored answer for this pincode came from (OSM_NOMINATIM, INDIA_POST_DIRECTORY or MANUAL), if it is stored. */
    public Optional<String> sourceOf(String pincode) { return directory.findByPincode(pincode).map(PincodeDirectoryEntry::getSource); }

    /** Coordinates of a pincode that must exist (e.g. a warehouse's). Empty when it cannot be resolved for any reason. */
    public Optional<GeoPoint> pointOf(String pincode) {
        try { PincodeInfo i = resolve(pincode); return i.found() ? Optional.of(i.point()) : Optional.empty(); }
        catch (ApiException e) { log.warn("pincode.point.unavailable pincode={} reason={}", pincode, e.getMessage()); return Optional.empty(); }
    }

    private void store(String pincode, PincodeDirectoryEntry existing, PincodeLocation loc) {
        if (geocoder.sourceName() == null) return;
        PincodeDirectoryEntry e = existing != null ? existing : new PincodeDirectoryEntry();
        e.setPincode(pincode); e.setSource(geocoder.sourceName()); e.setFetchedAt(Instant.now(clock));
        if (loc == null) { e.setLookupStatus(PincodeDirectoryEntry.NOT_FOUND); e.setLatitude(null); e.setLongitude(null); }
        else {
            e.setLookupStatus(PincodeDirectoryEntry.FOUND); e.setPlaceName(trim(loc.placeName(), 120)); e.setDistrict(trim(loc.district(), 80)); e.setState(trim(loc.state(), 60));
            e.setLatitude(BigDecimal.valueOf(loc.point().latitude()).setScale(6, RoundingMode.HALF_UP)); e.setLongitude(BigDecimal.valueOf(loc.point().longitude()).setScale(6, RoundingMode.HALF_UP));
        }
        try { directory.saveAndFlush(e); }
        catch (DataIntegrityViolationException race) { log.debug("pincode {} stored concurrently", pincode); }   // another request stored it first: same data
    }

    static PincodeInfo info(PincodeDirectoryEntry e) { return new PincodeInfo(e.getPincode(), true, GeoPoint.of(e.getLatitude(), e.getLongitude()), e.getPlaceName(), e.getDistrict(), e.getState()); }
    private static String trim(String s, int max) { return s == null ? null : s.length() > max ? s.substring(0, max) : s; }
}
