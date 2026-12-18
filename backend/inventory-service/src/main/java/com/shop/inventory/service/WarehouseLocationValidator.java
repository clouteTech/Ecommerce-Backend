package com.shop.inventory.service;

import com.shop.inventory.api.dto.WarehouseDtos.LocationValidation;
import com.shop.inventory.api.dto.WarehouseDtos.PincodeCheck;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationRequest;
import com.shop.inventory.domain.WarehouseLocation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Decides whether a warehouse location is complete and consistent enough to be ACTIVE. Pure logic: the pincode lookup is done by the caller.
 * <ol>
 *   <li>Required: city, state, pincode. Name and street address are optional: without an address the location is pincode-level only
 *       (precision PINCODE) and a warning says so.</li>
 *   <li>The pincode must exist in the India pincode directory (format alone is not enough).</li>
 *   <li>The state must be the pincode's state (spelling variants such as Orissa/Odisha or NCT of Delhi/Delhi are accepted).</li>
 *   <li>Supplied coordinates must lie within {@code maxDistanceKm} of the pincode's centre; without them the centre is used.</li>
 *   <li>A city that matches neither the pincode's place nor its district is a warning, not an error: directory place names vary.</li>
 * </ol>
 */
@Component
public class WarehouseLocationValidator {
    static final double EARTH_RADIUS_KM = 6371.0088;

    private final double maxDistanceKm;

    public WarehouseLocationValidator(@Value("${app.warehouse-location.max-coordinate-distance-km:25}") double maxDistanceKm) {
        if (maxDistanceKm <= 0) throw new IllegalArgumentException("app.warehouse-location.max-coordinate-distance-km must be positive");
        this.maxDistanceKm = maxDistanceKm;
    }

    public double maxDistanceKm() { return maxDistanceKm; }

    public LocationValidation validate(WarehouseLocationRequest r, PincodeCheck pin) {
        Map<String, String> errors = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        required(errors, "city", r.city());
        required(errors, "state", r.state());
        required(errors, "pincode", r.pincode());
        if ((r.latitude() == null) != (r.longitude() == null)) errors.put("latitude", "latitude and longitude must be given together");

        BigDecimal lat = null, lon = null; String source = null; Double distance = null;
        String status = pin == null ? null : pin.status();
        if (r.pincode() != null && !r.pincode().isBlank() && status != null) {
            switch (status) {
                case PincodeDirectoryClient.INVALID_FORMAT -> errors.put("pincode", "must be a 6-digit Indian PIN code (first digit 1-9)");
                case PincodeDirectoryClient.NOT_FOUND -> errors.put("pincode", "pincode " + r.pincode() + " was not found in the India pincode directory");
                case PincodeDirectoryClient.UNAVAILABLE -> errors.put("pincode", "pincode " + r.pincode() + " could not be verified right now; try again shortly");
                case PincodeDirectoryClient.FOUND -> {
                    if (pin.latitude() == null || pin.longitude() == null) { errors.put("pincode", "the directory has no coordinates for pincode " + r.pincode()); break; }
                    if (pin.state() == null) warnings.add("The directory does not list a state for pincode " + r.pincode() + "; the state could not be cross-checked.");
                    else if (r.state() != null && !r.state().isBlank() && !normState(r.state()).equals(normState(pin.state())))
                        errors.put("state", "'" + r.state().trim() + "' does not match pincode " + r.pincode() + ", which is in " + pin.state());
                    if (r.city() != null && !r.city().isBlank() && !cityMatches(r.city(), pin.placeName(), pin.district()))
                        warnings.add("City '" + r.city().trim() + "' is neither the pincode's place (" + nz(pin.placeName()) + ") nor its district (" + nz(pin.district()) + "). Check the pincode.");
                    if (r.latitude() != null && r.longitude() != null) {
                        double d = haversineKm(r.latitude().doubleValue(), r.longitude().doubleValue(), pin.latitude().doubleValue(), pin.longitude().doubleValue());
                        distance = round1(d);
                        if (d > maxDistanceKm) {
                            String why = String.format(Locale.ROOT, "is %.1f km from the centre of pincode %s (limit %.0f km): check the coordinates or the pincode", d, r.pincode(), maxDistanceKm);
                            errors.put("latitude", why); errors.put("longitude", why);
                        } else { lat = scale(r.latitude()); lon = scale(r.longitude()); source = WarehouseLocation.ADMIN_SUPPLIED; }
                    } else {
                        lat = scale(pin.latitude()); lon = scale(pin.longitude()); source = WarehouseLocation.PINCODE_CENTROID;
                        warnings.add("No coordinates were given, so the centre of pincode " + r.pincode() + " is used; distances are approximate. Add the warehouse's own latitude/longitude for precise distances.");
                    }
                }
                default -> errors.put("pincode", "unexpected directory answer " + status);
            }
        }
        boolean valid = errors.isEmpty() && source != null;
        boolean hasAddress = r.address() != null && !r.address().isBlank();
        String precision = !valid ? null
                : WarehouseLocation.ADMIN_SUPPLIED.equals(source) ? WarehouseLocation.PRECISION_COORDINATES
                : hasAddress ? WarehouseLocation.PRECISION_ADDRESS : WarehouseLocation.PRECISION_PINCODE;
        if (!hasAddress) warnings.add("No street address was given: the location is pincode-level only. Add the address before couriers are booked for pick-up.");
        if (r.warehouseName() == null || r.warehouseName().isBlank()) warnings.add("No warehouse name was given; the warehouse code is shown instead.");
        return new LocationValidation(valid, pin, valid ? lat : null, valid ? lon : null, valid ? source : null, precision, distance, errors, warnings);
    }

    // ---- helpers (package-private for tests) ----

    private static void required(Map<String, String> errors, String field, String v) { if (v == null || v.isBlank()) errors.put(field, "is required to activate the warehouse"); }

    static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1), dLon = Math.toRadians(lon2 - lon1);
        double a = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * EARTH_RADIUS_KM * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /** Official name variants of Indian states and union territories, reduced to letters only. */
    private static final Map<String, String> STATE_ALIASES = Map.ofEntries(
            Map.entry("orissa", "odisha"), Map.entry("pondicherry", "puducherry"), Map.entry("uttaranchal", "uttarakhand"),
            Map.entry("chattisgarh", "chhattisgarh"), Map.entry("chhatisgarh", "chhattisgarh"), Map.entry("telengana", "telangana"),
            Map.entry("nctofdelhi", "delhi"), Map.entry("nationalcapitalterritoryofdelhi", "delhi"), Map.entry("newdelhi", "delhi"), Map.entry("delhinct", "delhi"),
            Map.entry("andamanandnicobar", "andamanandnicobarislands"), Map.entry("andamannicobarislands", "andamanandnicobarislands"),
            Map.entry("jk", "jammuandkashmir"), Map.entry("dadraandnagarhaveli", "dadraandnagarhavelianddamananddiu"),
            Map.entry("damananddiu", "dadraandnagarhavelianddamananddiu"));

    static String normState(String s) {
        String k = s.toLowerCase(Locale.ROOT).replace("&", "and").replaceAll("[^a-z]", "");
        if (k.startsWith("the")) k = k.substring(3);
        if (k.startsWith("stateof")) k = k.substring(7);
        return STATE_ALIASES.getOrDefault(k, k);
    }

    /** Renamed cities: old and new names count as the same place. */
    private static final Map<String, String> CITY_ALIASES = Map.ofEntries(
            Map.entry("bangalore", "bengaluru"), Map.entry("bombay", "mumbai"), Map.entry("madras", "chennai"), Map.entry("calcutta", "kolkata"),
            Map.entry("gurgaon", "gurugram"), Map.entry("poona", "pune"), Map.entry("baroda", "vadodara"), Map.entry("cochin", "kochi"),
            Map.entry("trivandrum", "thiruvananthapuram"), Map.entry("mysore", "mysuru"), Map.entry("mangalore", "mangaluru"),
            Map.entry("benares", "varanasi"), Map.entry("banaras", "varanasi"), Map.entry("pondicherry", "puducherry"), Map.entry("allahabad", "prayagraj"),
            Map.entry("belgaum", "belagavi"), Map.entry("hubli", "hubballi"), Map.entry("vizag", "visakhapatnam"), Map.entry("calicut", "kozhikode"));

    static String normCity(String s) {
        if (s == null) return "";
        String k = s.toLowerCase(Locale.ROOT).replaceAll("\\b(district|city|urban|rural|zone|ward|division|taluk|tehsil|mandal)\\b", " ").replaceAll("[^a-z]", "");
        for (Map.Entry<String, String> e : CITY_ALIASES.entrySet()) k = k.replace(e.getKey(), e.getValue());
        return k;
    }

    static boolean cityMatches(String city, String place, String district) {
        String c = normCity(city);
        if (c.isEmpty()) return false;
        for (String other : new String[]{place, district}) {
            String o = normCity(other);
            if (!o.isEmpty() && (o.contains(c) || c.contains(o))) return true;
        }
        return false;
    }

    private static BigDecimal scale(BigDecimal d) { return d.setScale(6, RoundingMode.HALF_UP); }
    private static double round1(double d) { return Math.round(d * 10.0) / 10.0; }
    private static String nz(String s) { return s == null ? "unknown" : s; }
}
