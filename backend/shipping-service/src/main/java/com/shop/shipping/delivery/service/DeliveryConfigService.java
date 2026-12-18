package com.shop.shipping.delivery.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.*;
import com.shop.shipping.delivery.domain.DeliveryEntities.DeliveryEstimationRule;
import com.shop.shipping.delivery.domain.DeliveryEntities.DeliveryHoliday;
import com.shop.shipping.delivery.domain.DeliveryEntities.PincodeServiceability;
import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.repo.DeliveryEstimationRuleRepository;
import com.shop.shipping.delivery.repo.DeliveryHolidayRepository;
import com.shop.shipping.delivery.repo.PincodeServiceabilityRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;

/** Administrator-managed delivery configuration: transit bands, holidays, serviceability and the pincode dataset import. */
@Service
public class DeliveryConfigService {
    private static final Logger log = LoggerFactory.getLogger(DeliveryConfigService.class);
    private final DeliveryEstimationRuleRepository rules; private final DeliveryHolidayRepository holidays; private final PincodeServiceabilityRepository serviceability;
    private final JdbcTemplate jdbc; private final InternalClient authz; private final Clock clock;

    public DeliveryConfigService(DeliveryEstimationRuleRepository rules, DeliveryHolidayRepository holidays, PincodeServiceabilityRepository serviceability, JdbcTemplate jdbc,
                                 @Qualifier("authzClient") InternalClient authz, Clock clock) {
        this.rules = rules; this.holidays = holidays; this.serviceability = serviceability; this.jdbc = jdbc; this.authz = authz; this.clock = clock;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    void require(AuthUser u, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }

    // ---- transit bands ----
    public List<RuleView> rules(AuthUser u) { require(u, "VIEW_ORDERS"); return rules.findAllByOrderByShippingMethodAscMinKmAsc().stream().map(DeliveryConfigService::view).toList(); }

    /**
     * Replaces every active band of a method in one transaction. The bands must start at 0 km, follow on without gaps or overlaps, and end
     * unbounded, so every distance maps to exactly one band. Old bands are kept inactive for audit.
     */
    @Transactional
    public List<RuleView> replaceRules(AuthUser u, String method, RulesReplaceRequest req) {
        require(u, "MANAGE_PLATFORM_CONFIG");
        if (!method.matches("STANDARD|EXPRESS")) throw ApiException.badRequest("METHOD_INVALID", "Shipping method must be STANDARD or EXPRESS");
        List<RuleBand> bands = req.bands().stream().sorted(Comparator.comparing(RuleBand::minKm)).toList();
        validateBands(bands);
        rules.deactivateMethod(method);
        for (RuleBand b : bands) {
            DeliveryEstimationRule r = new DeliveryEstimationRule(); r.setShippingMethod(method); r.setMinKm(b.minKm()); r.setMaxKm(b.maxKm()); r.setMinDays(b.minDays()); r.setMaxDays(b.maxDays());
            r.setUpdatedBy(u.userId().toString()); rules.save(r);
        }
        rules.flush();
        log.info("delivery.rules.replaced method={} bands={} by={}", method, bands.size(), u.userId());
        return rules.findByShippingMethodAndActiveTrueOrderByMinKmAsc(method).stream().map(DeliveryConfigService::view).toList();
    }

    static void validateBands(List<RuleBand> bands) {
        if (bands.get(0).minKm().signum() != 0) throw ApiException.badRequest("BANDS_INVALID", "The first band must start at 0 km");
        for (int i = 0; i < bands.size(); i++) {
            RuleBand b = bands.get(i); boolean last = i == bands.size() - 1;
            if (b.minDays() > b.maxDays()) throw ApiException.badRequest("BANDS_INVALID", "Minimum days cannot exceed maximum days (band from " + b.minKm() + " km)");
            if (last && b.maxKm() != null) throw ApiException.badRequest("BANDS_INVALID", "The last band must have no upper limit");
            if (!last && (b.maxKm() == null || b.maxKm().compareTo(b.minKm()) <= 0)) throw ApiException.badRequest("BANDS_INVALID", "Each band except the last needs an upper limit above its lower limit");
            if (!last && b.maxKm().compareTo(bands.get(i + 1).minKm()) != 0) throw ApiException.badRequest("BANDS_INVALID", "Bands must follow on without gaps or overlaps (" + b.maxKm() + " km)");
        }
    }

    static RuleView view(DeliveryEstimationRule r) { return new RuleView(r.getId(), r.getShippingMethod(), r.getMinKm(), r.getMaxKm(), r.getMinDays(), r.getMaxDays(), r.isActive(), r.getUpdatedAt()); }

    // ---- holidays ----
    public List<HolidayView> holidays(AuthUser u) {
        require(u, "VIEW_ORDERS");
        return holidays.findByHolidayDateGreaterThanEqualOrderByHolidayDateAsc(LocalDate.now(clock).minusDays(30)).stream().map(h -> new HolidayView(h.getId(), h.getHolidayDate(), h.getName(), h.getState(), h.isActive())).toList();
    }

    @Transactional
    public HolidayView addHoliday(AuthUser u, HolidayRequest r) {
        require(u, "MANAGE_PLATFORM_CONFIG");
        DeliveryHoliday h = new DeliveryHoliday(); h.setHolidayDate(r.date()); h.setName(r.name().trim()); h.setState(r.state() == null || r.state().isBlank() ? null : r.state().trim()); h.setCreatedBy(u.userId().toString());
        h = holidays.saveAndFlush(h);   // duplicate date+state -> 409 DATA_CONFLICT from the unique index
        return new HolidayView(h.getId(), h.getHolidayDate(), h.getName(), h.getState(), h.isActive());
    }

    @Transactional
    public void removeHoliday(AuthUser u, UUID id) {
        require(u, "MANAGE_PLATFORM_CONFIG");
        DeliveryHoliday h = holidays.findById(id).orElseThrow(() -> ApiException.notFound("HOLIDAY_NOT_FOUND", "Holiday not found"));
        h.setActive(false); holidays.save(h);
    }

    // ---- serviceability ----
    public List<ServiceabilityRuleView> serviceability(AuthUser u) { require(u, "VIEW_ORDERS"); return serviceability.findAllByOrderByPincodePrefixAsc().stream().map(DeliveryConfigService::view).toList(); }

    @Transactional
    public ServiceabilityRuleView upsertServiceability(AuthUser u, String prefix, ServiceabilityRuleRequest r) {
        require(u, "MANAGE_PLATFORM_CONFIG");
        if (prefix == null || !prefix.matches("^[1-9][0-9]{2}([0-9]{3})?$")) throw ApiException.badRequest("PREFIX_INVALID", "Use a 6-digit pincode or its first 3 digits (sorting district)");
        PincodeServiceability s = serviceability.findByPincodePrefix(prefix).orElseGet(() -> { PincodeServiceability n = new PincodeServiceability(); n.setPincodePrefix(prefix); return n; });
        s.setServiceable(r.serviceable()); s.setCodAvailable(r.codAvailable()); s.setExpressAvailable(r.expressAvailable());
        s.setCarrierCodes(r.carrierCodes() == null || r.carrierCodes().isBlank() ? null : r.carrierCodes()); s.setAdditionalTransitDays(r.additionalTransitDays());
        s.setNotes(r.notes()); s.setUpdatedBy(u.userId().toString());
        return view(serviceability.saveAndFlush(s));
    }

    static ServiceabilityRuleView view(PincodeServiceability s) { return new ServiceabilityRuleView(s.getId(), s.getPincodePrefix(), s.isServiceable(), s.isCodAvailable(), s.isExpressAvailable(), s.getCarrierCodes(), s.getAdditionalTransitDays(), s.getNotes(), s.getUpdatedAt()); }

    // ---- pincode dataset import ----

    /**
     * Imports the India Post "All India Pincode Directory" CSV (data.gov.in; columns include pincode, officename, district, statename,
     * latitude, longitude, delivery). One centroid per pincode: the first delivery office with coordinates inside India, else any such office.
     * Rows with missing ("NA") or out-of-range coordinates are skipped. MANUAL entries are never overwritten.
     */
    public PincodeImportResult importIndiaPostDirectory(AuthUser u, InputStream csv) {
        require(u, "MANAGE_PLATFORM_CONFIG");
        int read = 0, skipped = 0; Map<String, String[]> best = new LinkedHashMap<>(); Map<String, Boolean> bestIsDelivery = new HashMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(csv, StandardCharsets.UTF_8))) {
            String headerLine = in.readLine();
            if (headerLine == null) throw ApiException.badRequest("CSV_EMPTY", "The file is empty");
            List<String> header = parseCsvLine(headerLine.replace("﻿", "")).stream().map(h -> h.trim().toLowerCase()).toList();
            int iPin = col(header, "pincode"), iOffice = col(header, "officename"), iDist = col(header, "district"), iState = col(header, "statename"), iLat = col(header, "latitude"), iLon = col(header, "longitude");
            int iDel = header.indexOf("delivery");
            for (String line; (line = in.readLine()) != null; ) {
                if (line.isBlank()) continue; read++;
                List<String> c = parseCsvLine(line);
                if (c.size() <= Math.max(iLat, iLon)) { skipped++; continue; }
                String pin = c.get(iPin).trim();
                Double lat = num(c.get(iLat)), lon = num(c.get(iLon));
                if (!PincodeDirectoryService.wellFormed(pin) || lat == null || lon == null || !inIndia(lat, lon)) { skipped++; continue; }
                boolean delivery = iDel >= 0 && c.size() > iDel && c.get(iDel).trim().equalsIgnoreCase("Delivery");
                if (!best.containsKey(pin) || (delivery && !bestIsDelivery.get(pin))) {
                    best.put(pin, new String[]{pin, title(c.get(iOffice)), title(c.get(iDist)), title(c.get(iState)), lat.toString(), lon.toString()}); bestIsDelivery.put(pin, delivery);
                }
            }
        } catch (IOException e) { throw ApiException.badRequest("CSV_UNREADABLE", "The file could not be read"); }
        List<Object[]> batch = new ArrayList<>(); int imported = 0;
        for (String[] r : best.values()) {
            batch.add(new Object[]{r[0], cut(r[1], 120), cut(r[2], 80), cut(r[3], 60), new BigDecimal(r[4]).setScale(6, java.math.RoundingMode.HALF_UP), new BigDecimal(r[5]).setScale(6, java.math.RoundingMode.HALF_UP)});
            if (batch.size() == 1000) { imported += upsert(batch); batch.clear(); }
        }
        if (!batch.isEmpty()) imported += upsert(batch);
        log.info("pincode.import source=INDIA_POST_DIRECTORY rows={} pincodes={} skipped={} by={}", read, imported, skipped, u.userId());
        return new PincodeImportResult(read, imported, skipped);
    }

    int upsert(List<Object[]> rows) {
        int[] r = jdbc.batchUpdate("insert into pincode_directory (pincode, lookup_status, place_name, district, state, latitude, longitude, source, fetched_at) values (?, 'FOUND', ?, ?, ?, ?, ?, 'INDIA_POST_DIRECTORY', now()) "
                + "on conflict (pincode) do update set lookup_status = 'FOUND', place_name = excluded.place_name, district = excluded.district, state = excluded.state, latitude = excluded.latitude, "
                + "longitude = excluded.longitude, source = excluded.source, fetched_at = now(), updated_at = now() where pincode_directory.source <> 'MANUAL'", rows);
        return Arrays.stream(r).map(x -> x > 0 || x == java.sql.Statement.SUCCESS_NO_INFO ? 1 : 0).sum();
    }

    static boolean inIndia(double lat, double lon) { return lat >= GeoPoint.MIN_LAT && lat <= GeoPoint.MAX_LAT && lon >= GeoPoint.MIN_LON && lon <= GeoPoint.MAX_LON; }
    static int col(List<String> header, String name) { int i = header.indexOf(name); if (i < 0) throw ApiException.badRequest("CSV_COLUMN_MISSING", "The CSV has no '" + name + "' column"); return i; }
    static Double num(String s) { try { String t = s.trim(); return t.isEmpty() || t.equalsIgnoreCase("NA") ? null : Double.valueOf(t); } catch (NumberFormatException e) { return null; } }
    static String title(String s) { String t = s.trim(); return t.isEmpty() || t.equalsIgnoreCase("NA") ? null : t; }
    static String cut(String s, int n) { return s == null ? null : s.length() > n ? s.substring(0, n) : s; }

    /** RFC 4180 line: commas, double-quoted fields, "" as an escaped quote. */
    static List<String> parseCsvLine(String line) {
        List<String> out = new ArrayList<>(); StringBuilder cur = new StringBuilder(); boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (q) { if (ch == '"') { if (i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; } else q = false; } else cur.append(ch); }
            else if (ch == '"') q = true; else if (ch == ',') { out.add(cur.toString()); cur.setLength(0); } else cur.append(ch);
        }
        out.add(cur.toString()); return out;
    }
}
