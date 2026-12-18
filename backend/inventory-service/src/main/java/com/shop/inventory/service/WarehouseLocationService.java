package com.shop.inventory.service;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.inventory.api.dto.WarehouseDtos.FulfilmentOption;
import com.shop.inventory.api.dto.WarehouseDtos.LocationValidation;
import com.shop.inventory.api.dto.WarehouseDtos.PincodeCheck;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationUpdateResult;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationRequest;
import com.shop.inventory.api.dto.WarehouseDtos.WarehouseLocationView;
import com.shop.inventory.domain.Entities.Item;
import com.shop.inventory.domain.WarehouseLocation;
import com.shop.inventory.domain.repo.ItemRepository;
import com.shop.inventory.domain.repo.WarehouseLocationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Warehouse location master data and the stock-by-location view used for delivery planning. Reads never reserve stock. */
@Service
public class WarehouseLocationService {
    private static final Logger log = LoggerFactory.getLogger(WarehouseLocationService.class);
    static final String CODE_PATTERN = "^[A-Z0-9_-]{1,30}$";

    private final WarehouseLocationRepository warehouses; private final ItemRepository items; private final Downstream down;
    private final PincodeDirectoryClient pincodes; private final WarehouseLocationValidator validator; private final Clock clock;

    public WarehouseLocationService(WarehouseLocationRepository warehouses, ItemRepository items, Downstream down,
                                    PincodeDirectoryClient pincodes, WarehouseLocationValidator validator, Clock clock) {
        this.warehouses = warehouses; this.items = items; this.down = down; this.pincodes = pincodes; this.validator = validator; this.clock = clock;
    }

    public static WarehouseLocationView view(WarehouseLocation w) {
        return new WarehouseLocationView(w.getWarehouseId(), w.getWarehouseCode(), w.getWarehouseName(), w.getAddress(), w.getCity(), w.getState(), w.getCountry(), w.getPincode(),
                w.getLatitude(), w.getLongitude(), w.getProcessingDays(), w.getCutoffTime(), w.getActiveStatus(), w.hasLocation(),
                w.getCoordinateSource(), w.getLocationPrecision(), w.getLocationVerifiedAt(), w.getUpdatedAt());
    }

    @Transactional(readOnly = true)
    public List<WarehouseLocationView> list() { return warehouses.findAllByOrderByWarehouseCodeAsc().stream().map(WarehouseLocationService::view).toList(); }

    @Transactional(readOnly = true)
    public WarehouseLocationView one(String code) { return view(find(normalise(code))); }

    /**
     * Saves a warehouse's location (administrators with MANAGE_PLATFORM_CONFIG only). Only existing warehouse codes can be configured;
     * codes are registered when stock is first received there.
     * <ul>
     *   <li>PENDING_LOCATION: stored as a draft (fields may be missing); unverified, excluded from delivery estimates.</li>
     *   <li>ACTIVE / INACTIVE: the pincode is looked up in the India pincode directory and the location verified. If anything is missing
     *       or inconsistent nothing is saved (422 with every problem in fieldErrors); if the directory cannot be reached, 503.</li>
     * </ul>
     * inventory_items and the other stock tables are never touched here.
     */
    @Transactional
    public WarehouseLocationUpdateResult upsert(AuthUser u, String codeIn, WarehouseLocationRequest r) {
        down.require(u.userId(), u.userType(), "MANAGE_PLATFORM_CONFIG");
        String code = normalise(codeIn);
        WarehouseLocation w = find(code);
        String target = r.activeStatus();
        LocationValidation v = check(r);
        boolean activate = !WarehouseLocation.PENDING_LOCATION.equals(target);
        if (activate && !v.valid()) {
            if (v.pincode() != null && PincodeDirectoryClient.UNAVAILABLE.equals(v.pincode().status()))
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LOCATION_VERIFICATION_UNAVAILABLE", "The pincode directory could not be reached, so the location was not verified or saved. Try again shortly.");
            log.info("warehouse.location.rejected code={} target={} problems={}", code, target, v.errors().keySet());
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "WAREHOUSE_LOCATION_INVALID",
                    "The location is incomplete or does not match the pincode, so " + code + " was not changed", v.errors());
        }
        w.setWarehouseName(trim(r.warehouseName())); w.setAddress(trim(r.address())); w.setCity(trim(r.city())); w.setState(trim(r.state())); w.setCountry("IN");
        w.setPincode(trim(r.pincode()));
        w.setProcessingDays(r.processingDays() == null ? 1 : r.processingDays());
        w.setCutoffTime(r.cutoffTime() == null ? LocalTime.of(14, 0) : r.cutoffTime());
        if (activate) {
            w.setLatitude(v.latitude()); w.setLongitude(v.longitude()); w.setCoordinateSource(v.coordinateSource()); w.setLocationPrecision(v.locationPrecision());
            w.setLocationVerifiedAt(Instant.now(clock)); w.setLocationVerifiedBy(u.userId());
        } else {   // a draft keeps what was typed, unverified
            w.setLatitude(r.latitude()); w.setLongitude(r.longitude()); w.setCoordinateSource(null); w.setLocationPrecision(null);
            w.setLocationVerifiedAt(null); w.setLocationVerifiedBy(null);
        }
        w.setActiveStatus(target);
        WarehouseLocation saved = warehouses.saveAndFlush(w);
        log.info("warehouse.location.updated code={} pincode={} status={} coordinateSource={} precision={} by={}", code, saved.getPincode(), saved.getActiveStatus(), saved.getCoordinateSource(), saved.getLocationPrecision(), u.userId());
        return new WarehouseLocationUpdateResult(view(saved), v);
    }

    /** Dry run: verifies a location exactly as an activation would, and saves nothing. */
    @Transactional(readOnly = true)
    public LocationValidation validate(AuthUser u, String codeIn, WarehouseLocationRequest r) {
        down.require(u.userId(), u.userType(), "MANAGE_PLATFORM_CONFIG");
        find(normalise(codeIn));
        return check(r);
    }

    private LocationValidation check(WarehouseLocationRequest r) {
        PincodeCheck pin = r.pincode() == null || r.pincode().isBlank() ? null : pincodes.lookup(r.pincode().trim());
        return validator.validate(r, pin);
    }

    private static String trim(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    /** Called when stock is received into a code nobody registered yet: it appears for administrators to complete, and is excluded from estimates until then. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void ensureRegistered(String code) { if (warehouses.registerIfAbsent(code) == 1) log.info("warehouse.registered code={} status=PENDING_LOCATION", code); }

    /**
     * Free stock per warehouse for the given SKUs or product, joined with each warehouse's location. Read-only: stock is reserved only at checkout.
     * Rows with nothing available are kept (availableQuantity 0) so callers can tell "out of stock" from "unknown SKU".
     */
    @Transactional(readOnly = true)
    public List<FulfilmentOption> fulfilmentOptions(List<String> skus, String productId) {
        List<Item> found;
        if (productId != null && !productId.isBlank()) found = items.findByProductIdOrderBySkuAscWarehouseCodeAsc(productId.trim());
        else if (skus != null && !skus.isEmpty()) found = items.findBySkuInOrderBySkuAscWarehouseCodeAsc(skus.stream().map(s -> s.trim().toUpperCase()).filter(s -> !s.isEmpty()).distinct().limit(100).toList());
        else throw ApiException.badRequest("SKUS_OR_PRODUCT_REQUIRED", "Give skus or productId");
        Map<String, WarehouseLocation> byCode = warehouses.findByWarehouseCodeIn(found.stream().map(Item::getWarehouseCode).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(WarehouseLocation::getWarehouseCode, Function.identity()));
        return found.stream().map(i -> {
            WarehouseLocation w = byCode.get(i.getWarehouseCode());
            return new FulfilmentOption(i.getSku(), i.getProductId(), i.getSellerId().toString(), i.getWarehouseCode(), Math.max(i.available(), 0), w == null ? null : view(w));
        }).toList();
    }

    WarehouseLocation find(String code) { return warehouses.findByWarehouseCode(code).orElseThrow(() -> ApiException.notFound("WAREHOUSE_NOT_FOUND", "No warehouse has the code " + code)); }

    static String normalise(String code) {
        String c = code == null ? "" : code.trim().toUpperCase();
        if (!c.matches(CODE_PATTERN)) throw ApiException.badRequest("WAREHOUSE_CODE_INVALID", "Warehouse codes use letters, digits, '-' and '_' (max 30)");
        return c;
    }
}
