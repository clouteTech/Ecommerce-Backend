package com.shop.inventory.service;

import com.shop.common.client.InternalClient;
import com.shop.common.web.ApiException;
import com.shop.inventory.api.dto.WarehouseDtos.PincodeCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * Looks a pincode up in the India pincode directory owned by shipping-service (its internal API; shipping_db is never read here).
 * The directory answers from its stored dataset (India Post import or earlier lookups) and otherwise asks its geocoding provider.
 */
@Component
public class PincodeDirectoryClient {
    private static final Logger log = LoggerFactory.getLogger(PincodeDirectoryClient.class);
    private static final Pattern FORMAT = Pattern.compile("^[1-9][0-9]{5}$");
    public static final String FOUND = "FOUND", NOT_FOUND = "NOT_FOUND", INVALID_FORMAT = "INVALID_FORMAT", UNAVAILABLE = "UNAVAILABLE";

    private final InternalClient shipping;
    public PincodeDirectoryClient(@Qualifier("shippingClient") InternalClient shipping) { this.shipping = shipping; }

    /** Never throws: an outage comes back as status UNAVAILABLE so callers can tell "cannot check now" from "does not exist". */
    public PincodeCheck lookup(String pincode) {
        if (pincode == null || !FORMAT.matcher(pincode).matches()) return new PincodeCheck(pincode, INVALID_FORMAT, null, null, null, null, null, null);
        try {
            PincodeCheck r = shipping.get("/api/internal/shipping/pincodes/" + pincode, PincodeCheck.class);
            if (r == null || r.status() == null) return unavailable(pincode, "empty response");
            return r;
        } catch (ApiException e) {
            return unavailable(pincode, e.code() + " " + e.getMessage());
        }
    }

    private static PincodeCheck unavailable(String pincode, String why) {
        log.warn("warehouse.pincode.lookup_unavailable pincode={} reason={}", pincode, why);
        return new PincodeCheck(pincode, UNAVAILABLE, null, null, null, null, null, null);
    }
}
