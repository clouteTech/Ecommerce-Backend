package com.shop.shipping.delivery.service;

import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.*;
import com.shop.shipping.delivery.config.DeliveryProperties;
import com.shop.shipping.delivery.domain.DeliveryEntities.DeliveryEstimationRule;
import com.shop.shipping.delivery.domain.DeliveryEntities.DeliveryHoliday;
import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.repo.DeliveryEstimationRuleRepository;
import com.shop.shipping.delivery.repo.DeliveryHolidayRepository;
import com.shop.shipping.delivery.service.DeliveryDateCalculationService.DeliveryWindow;
import com.shop.shipping.delivery.service.InventoryGateway.StockOption;
import com.shop.shipping.delivery.service.InventoryGateway.Warehouse;
import com.shop.shipping.delivery.service.PincodeServiceabilityService.Serviceability;
import com.shop.shipping.delivery.service.WarehouseSelectionService.RankedWarehouse;
import com.shop.shipping.delivery.service.WarehouseSelectionService.Selection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The delivery-estimate pipeline: validate pincode -> serviceability and courier -> stock per warehouse -> nearest eligible warehouse ->
 * distance (km) -> transit band -> business-day calendar -> per-item dates, shipment groups (split shipments) and the overall window.
 * Read-only; recomputed on every call, so a changed pincode, stock level, rule or holiday is reflected immediately.
 */
@Service
public class DeliveryEstimationService {
    private static final Logger log = LoggerFactory.getLogger(DeliveryEstimationService.class);
    public static final String STANDARD = "STANDARD";

    /** fixedWarehouse: the warehouse already holding this item's reservation (checkout); null = choose the nearest with free stock. */
    public record Item(String sku, int quantity, String fixedWarehouse) {}
    public record Result(EstimateResponse response, List<AllocationPlanLine> plan) {}

    private final PincodeServiceabilityService serviceability; private final InventoryGateway inventory; private final WarehouseSelectionService selection;
    private final DeliveryDateCalculationService dates; private final PincodeDirectoryService directory; private final DeliveryEstimationRuleRepository rules;
    private final DeliveryHolidayRepository holidays; private final DeliveryProperties props; private final Clock clock;

    public DeliveryEstimationService(PincodeServiceabilityService serviceability, InventoryGateway inventory, WarehouseSelectionService selection, DeliveryDateCalculationService dates,
                                     PincodeDirectoryService directory, DeliveryEstimationRuleRepository rules, DeliveryHolidayRepository holidays,
                                     DeliveryProperties props, Clock clock) {
        this.serviceability = serviceability; this.inventory = inventory; this.selection = selection; this.dates = dates; this.directory = directory;
        this.rules = rules; this.holidays = holidays; this.props = props; this.clock = clock;
    }

    public Result estimate(String pincode, List<Item> items, String method) { return estimate(pincode, items, method, Instant.now(clock), null); }

    /** Every variant of a product (or just {@code sku}) for the product page. */
    public Result estimateForProduct(String productId, String pincode, String sku, Integer quantity, String method) {
        int qty = quantity == null ? 1 : quantity;
        List<StockOption> all = inventory.forProduct(productId);
        List<String> skus = sku != null ? List.of(sku.trim().toUpperCase()) : all.stream().map(StockOption::sku).distinct().sorted().toList();
        if (skus.isEmpty()) throw ApiException.notFound("PRODUCT_NOT_STOCKED", "This product has no stock records");
        Map<String, List<StockOption>> bySku = all.stream().collect(Collectors.groupingBy(o -> o.sku().toUpperCase()));
        return estimate(pincode, skus.stream().map(s -> new Item(s, qty, null)).toList(), method, Instant.now(clock), bySku);
    }

    Result estimate(String pincode, List<Item> itemsIn, String methodIn, Instant at, Map<String, List<StockOption>> preloaded) {
        long t0 = System.nanoTime();
        String method = methodIn == null || methodIn.isBlank() ? STANDARD : methodIn;
        ZonedDateTime now = at.atZone(props.zone());
        Serviceability sv = serviceability.check(pincode, method);
        if (!sv.serviceable()) {
            log.info("delivery.estimate pincode={} status={} items={}", sv.pincode().pincode(), sv.status(), itemsIn.size());
            return new Result(new EstimateResponse(false, false, sv.pincode().pincode(), sv.status(), sv.message(), sv.destination(), method, null, at,
                    List.of(), List.of(), false, null, null, false), List.of());
        }
        List<DeliveryEstimationRule> bands = rules.findByShippingMethodAndActiveTrueOrderByMinKmAsc(method);
        if (bands.isEmpty()) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DELIVERY_RULES_MISSING", "Delivery times are not configured for " + method.toLowerCase() + " shipping");

        Map<String, Item> items = merge(itemsIn);
        Map<String, List<StockOption>> stock = preloaded != null ? preloaded
                : inventory.forSkus(new ArrayList<>(items.keySet())).stream().collect(Collectors.groupingBy(o -> o.sku().toUpperCase()));
        GeoPoint destination = sv.pincode().point();
        Map<String, Optional<GeoPoint>> located = new HashMap<>();
        Function<Warehouse, Optional<GeoPoint>> locate = w -> located.computeIfAbsent(w.warehouseCode(), c -> {
            GeoPoint own = GeoPoint.of(w.latitude(), w.longitude());
            return own != null ? Optional.of(own) : directory.pointOf(w.pincode());   // fall back to the warehouse pincode's centroid
        });
        HolidayLookup cal = holidayLookup(now.toLocalDate(), stock.values().stream().flatMap(List::stream).map(StockOption::warehouse).filter(Objects::nonNull).map(Warehouse::state), sv.pincode().state());

        String basis = null; List<LineEstimate> lines = new ArrayList<>(); List<AllocationPlanLine> plan = new ArrayList<>(); Map<String, List<LineEstimate>> groups = new LinkedHashMap<>();
        for (Item it : items.values()) {
            List<StockOption> opts = stock.getOrDefault(it.sku(), List.of());
            boolean fixed = it.fixedWarehouse() != null;
            if (fixed) opts = opts.stream().filter(o -> o.warehouseCode().equalsIgnoreCase(it.fixedWarehouse())).toList();
            Selection sel = selection.select(destination, opts, it.quantity(), locate, fixed);
            plan.add(new AllocationPlanLine(it.sku(), sel.ranked().stream().map(RankedWarehouse::code).toList()));
            if (sel.status() != LineStatus.DELIVERABLE) { lines.add(unavailable(it, sel.status())); continue; }
            RankedWarehouse w = sel.chosen(); basis = w.distance().basis();
            DeliveryEstimationRule band = band(bands, w.distance().km(), method);
            int extra = sv.additionalTransitDays();
            Warehouse wh = w.warehouse();
            DeliveryWindow win = dates.calculate(now, wh.cutoffTime() == null ? props.defaultCutoff() : wh.cutoffTime(), wh.processingDays(),
                    band.getMinDays() + extra, band.getMaxDays() + extra, cal.forStates(wh.state(), sv.pincode().state()));
            LineEstimate le = new LineEstimate(it.sku(), it.quantity(), LineStatus.DELIVERABLE, null, w.code(), wh.city(), wh.state(), w.distance().km(), wh.processingDays(),
                    win.minTransitDays(), win.maxTransitDays(), win.dispatchDate(), win.estimatedDeliveryStart(), win.estimatedDeliveryEnd());
            lines.add(le); groups.computeIfAbsent(w.code(), k -> new ArrayList<>()).add(le);
        }
        List<ShipmentGroup> shipments = groups.values().stream().map(g -> new ShipmentGroup(g.get(0).warehouseCode(), g.get(0).warehouseCity(), g.stream().map(LineEstimate::sku).toList(),
                g.get(0).distanceKm(), max(g, LineEstimate::estimatedDeliveryStart), max(g, LineEstimate::estimatedDeliveryEnd))).toList();
        boolean deliverable = !lines.isEmpty() && lines.stream().allMatch(l -> l.status() == LineStatus.DELIVERABLE);
        List<LineEstimate> ok = lines.stream().filter(l -> l.status() == LineStatus.DELIVERABLE).toList();
        String message = deliverable ? sv.message() : ok.isEmpty() ? "None of these items can be delivered to " + sv.pincode().pincode() + " right now." : "Some items cannot be delivered to " + sv.pincode().pincode() + " right now.";
        EstimateResponse r = new EstimateResponse(true, deliverable, sv.pincode().pincode(), sv.status(), message, sv.destination(), method,
                basis, at, lines, shipments, shipments.size() > 1,
                ok.isEmpty() ? null : max(ok, LineEstimate::estimatedDeliveryStart), ok.isEmpty() ? null : max(ok, LineEstimate::estimatedDeliveryEnd), sv.codAvailable());
        log.info("delivery.estimate pincode={} method={} items={} deliverable={} split={} end={} ms={}", r.pincode(), method, lines.size(), deliverable, r.splitShipment(),
                r.estimatedDeliveryEnd(), (System.nanoTime() - t0) / 1_000_000);
        return new Result(r, plan);
    }

    /** Active band with the smallest upper bound that still covers the distance (upper bound inclusive; null = unbounded). */
    static DeliveryEstimationRule band(List<DeliveryEstimationRule> bands, BigDecimal km, String method) {
        return bands.stream().filter(b -> km.compareTo(b.getMinKm()) >= 0 && (b.getMaxKm() == null || km.compareTo(b.getMaxKm()) <= 0))
                .min(Comparator.comparing((DeliveryEstimationRule b) -> b.getMaxKm() == null ? BigDecimal.valueOf(Long.MAX_VALUE) : b.getMaxKm()))
                .orElseThrow(() -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DELIVERY_RULES_MISSING", "No " + method.toLowerCase() + " delivery band covers " + km + " km"));
    }

    static Map<String, Item> merge(List<Item> items) {
        Map<String, Item> m = new LinkedHashMap<>();
        for (Item i : items) {
            String sku = i.sku().trim().toUpperCase();
            m.merge(sku, new Item(sku, i.quantity(), i.fixedWarehouse()), (a, b) -> new Item(sku, a.quantity() + b.quantity(), a.fixedWarehouse() != null ? a.fixedWarehouse() : b.fixedWarehouse()));
        }
        return m;
    }

    static LineEstimate unavailable(Item it, LineStatus s) {
        String msg = switch (s) {
            case OUT_OF_STOCK -> "Out of stock";
            case INSUFFICIENT_STOCK -> "Not enough stock in any single warehouse for " + it.quantity() + " units";
            case UNKNOWN_SKU -> "Unknown product";
            case LOCATION_UNAVAILABLE -> "In stock, but a delivery date cannot be estimated yet";
            case DELIVERABLE -> null;
        };
        return new LineEstimate(it.sku(), it.quantity(), s, msg, null, null, null, null, null, null, null, null, null, null);
    }

    private static <T> LocalDate max(List<T> xs, Function<T, LocalDate> f) { return xs.stream().map(f).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null); }

    // ---- holidays ----
    record HolidayLookup(List<DeliveryHoliday> all) {
        /** National holidays plus those of the dispatching and the receiving state. */
        Set<LocalDate> forStates(String origin, String destination) {
            Set<String> s = new HashSet<>(); if (origin != null) s.add(origin.trim().toLowerCase()); if (destination != null) s.add(destination.trim().toLowerCase());
            return all.stream().filter(h -> h.getState() == null || s.contains(h.getState().trim().toLowerCase())).map(DeliveryHoliday::getHolidayDate).collect(Collectors.toSet());
        }
    }

    HolidayLookup holidayLookup(LocalDate from, java.util.stream.Stream<String> originStates, String destinationState) {
        Set<String> states = originStates.filter(Objects::nonNull).map(s -> s.trim().toLowerCase()).collect(Collectors.toCollection(HashSet::new));
        if (destinationState != null) states.add(destinationState.trim().toLowerCase());
        if (states.isEmpty()) states.add("");   // JPQL "in ()" needs at least one value
        return new HolidayLookup(holidays.applicable(from, from.plusDays(120), states));
    }
}
