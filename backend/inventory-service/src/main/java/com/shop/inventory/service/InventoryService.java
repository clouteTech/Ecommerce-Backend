package com.shop.inventory.service;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.inventory.config.AppProps;
import com.shop.inventory.domain.Entities.*;
import com.shop.inventory.domain.repo.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/** Stock rules. Every change is a single conditional UPDATE, so concurrent orders can never oversell or drive stock negative. */
@Service
public class InventoryService {
    private static final Logger log = LoggerFactory.getLogger(InventoryService.class);
    private final ItemRepository items; private final MovementRepository movements; private final ReservationRepository reservations;
    private final Downstream down; private final AppProps props; private final JdbcTemplate jdbc; private final WarehouseLocationService locations;

    public InventoryService(ItemRepository items, MovementRepository movements, ReservationRepository reservations, Downstream down, AppProps props, JdbcTemplate jdbc, WarehouseLocationService locations) {
        this.locations = locations; this.items = items; this.movements = movements; this.reservations = reservations; this.down = down; this.props = props; this.jdbc = jdbc;
    }

    public record ItemView(UUID id, UUID sellerId, String productId, String sku, String warehouseCode, int onHand, int reserved, int available, int lowStockThreshold, boolean lowStock, Instant updatedAt) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}
    /** preferredWarehouses: optional order in which warehouses are tried (nearest first); null or empty keeps the most-stock-first rule. */
    public record Line(String sku, int quantity, List<String> preferredWarehouses) {
        public Line(String sku, int quantity) { this(sku, quantity, null); }
    }
    public record Availability(int available, boolean inStock) {}

    static ItemView view(Item i) { int a = i.available(); return new ItemView(i.getId(), i.getSellerId(), i.getProductId(), i.getSku(), i.getWarehouseCode(), i.getQuantityOnHand(), i.getQuantityReserved(), a, i.getLowStockThreshold(), a <= i.getLowStockThreshold(), i.getUpdatedAt()); }

    UUID sellerId(AuthUser u) { down.require(u.userId(), u.userType(), "MANAGE_OWN_INVENTORY"); return down.sellerOf(u.userId()).sellerId(); }

    public UUID ownSeller(AuthUser u) { return sellerId(u); }

    <T> PageResult<T> page(Page<?> p, List<T> content) { return new PageResult<>(content, p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages()); }

    public PageResult<ItemView> list(UUID seller, String q, String warehouse, boolean lowOnly, int page, int size) {
        Page<Item> p = items.search(seller, q == null ? "" : q.trim(), warehouse == null ? "" : warehouse, lowOnly, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), Sort.by("sku").ascending().and(Sort.by("warehouseCode"))));
        return page(p, p.getContent().stream().map(InventoryService::view).toList());
    }

    public PageResult<ItemView> ownList(AuthUser u, String q, String wh, boolean low, int page, int size) { return list(sellerId(u), q, wh, low, page, size); }
    public List<String> warehouses(UUID seller) { return items.warehouses(seller); }
    public List<String> ownWarehouses(AuthUser u) { return warehouses(sellerId(u)); }

    public Map<String, Object> summary(UUID seller) {
        Object[] t = items.totals(seller).get(0); Map<String, Object> m = new LinkedHashMap<>();
        m.put("skus", ((Number) t[2]).longValue()); m.put("unitsOnHand", ((Number) t[0]).longValue()); m.put("unitsReserved", ((Number) t[1]).longValue());
        m.put("lowStock", items.countLow(seller)); m.put("outOfStock", items.countOut(seller)); m.put("activeReservations", reservations.countByStatus("ACTIVE"));
        return m;
    }

    @Transactional
    void move(UUID itemId, String type, int qty, String ref) {
        Movement m = new Movement(); m.setId(UUID.randomUUID()); m.setItemId(itemId); m.setMovementType(type); m.setQuantity(qty); m.setReference(ref.length() > 120 ? ref.substring(0, 120) : ref); movements.save(m);
    }

    @Transactional
    void outbox(UUID aggregate, String type, String json) { jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", aggregate, type, json); }

    /**
     * Raises LowStockDetected (in-app + email to the seller) when available stock first reaches the item's threshold.
     * Only on the crossing: while stock stays at or below the threshold, further changes raise nothing until it is restocked above it.
     */
    void checkLowStock(UUID itemId, int availableBefore, int thresholdBefore) {
        Item i = items.findById(itemId).orElse(null); if (i == null) return;
        boolean wasLow = availableBefore <= thresholdBefore, isLow = i.available() <= i.getLowStockThreshold();
        if (isLow && !wasLow) outbox(i.getId(), "LowStockDetected", "{\"sku\":\"" + i.getSku() + "\",\"warehouse\":\"" + i.getWarehouseCode() + "\",\"available\":" + i.available()
                + ",\"threshold\":" + i.getLowStockThreshold() + ",\"sellerId\":\"" + i.getSellerId() + "\"}");
    }

    /** Add stock for a SKU the seller owns (creates the stock record on first receipt). */
    @Transactional
    public ItemView receive(AuthUser u, String sku, String warehouse, int qty, String reference) {
        UUID seller = sellerId(u);
        String code = sku.trim().toUpperCase(), wh = warehouse == null || warehouse.isBlank() ? "MAIN" : warehouse.trim().toUpperCase();
        Downstream.SkuInfo[] found = down.skus(List.of(code));
        if (found.length == 0) throw ApiException.notFound("SKU_NOT_FOUND", "No product variant has the SKU " + code);
        Downstream.SkuInfo s = found[0];
        if (!seller.toString().equals(s.sellerId())) throw ApiException.notFound("SKU_NOT_FOUND", "No product variant has the SKU " + code);
        if ("ARCHIVED".equals(s.productStatus())) throw ApiException.conflict("PRODUCT_ARCHIVED", "Archived products cannot receive stock");
        Item item = items.findBySkuAndWarehouseCode(code, wh).orElse(null);
        if (item == null) { locations.ensureRegistered(wh); item = new Item(); item.setId(UUID.randomUUID()); item.setSellerId(seller); item.setProductId(s.productId()); item.setSku(code); item.setWarehouseCode(wh); item = items.saveAndFlush(item); }
        else if (!item.getSellerId().equals(seller)) throw ApiException.notFound("SKU_NOT_FOUND", "No product variant has the SKU " + code);
        if (items.adjust(item.getId(), qty) != 1) throw ApiException.conflict("ADJUST_FAILED", "Stock could not be updated");
        move(item.getId(), "RECEIPT", qty, reference == null || reference.isBlank() ? "Stock received" : reference.trim());
        return view(items.findById(item.getId()).orElseThrow());
    }

    @Transactional
    public ItemView adjust(AuthUser u, UUID itemId, int delta, String reason) {
        UUID seller = sellerId(u);
        Item item = items.findById(itemId).filter(i -> i.getSellerId().equals(seller)).orElseThrow(() -> ApiException.notFound("ITEM_NOT_FOUND", "Stock record not found"));
        if (delta == 0) throw ApiException.badRequest("ZERO_ADJUSTMENT", "The adjustment must not be zero");
        if (items.adjust(item.getId(), delta) != 1) throw ApiException.conflict("BELOW_RESERVED", "Stock cannot go below the quantity already reserved for orders (" + item.getQuantityReserved() + ")");
        move(item.getId(), "ADJUSTMENT", delta, reason);
        checkLowStock(itemId, item.available(), item.getLowStockThreshold());
        return view(items.findById(itemId).orElseThrow());
    }

    @Transactional
    public ItemView setThreshold(AuthUser u, UUID itemId, int threshold) {
        UUID seller = sellerId(u);
        Item item = items.findById(itemId).filter(i -> i.getSellerId().equals(seller)).orElseThrow(() -> ApiException.notFound("ITEM_NOT_FOUND", "Stock record not found"));
        int availableBefore = item.available(), thresholdBefore = item.getLowStockThreshold();
        item.setLowStockThreshold(threshold); items.saveAndFlush(item);
        checkLowStock(itemId, availableBefore, thresholdBefore); // e.g. 50 in stock and the threshold raised to 50 -> alert now
        return view(items.findById(itemId).orElseThrow());
    }

    public PageResult<Map<String, Object>> movementsOf(UUID seller, UUID itemId, String type, int page, int size) {
        PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        if (itemId != null) {
            Item i = items.findById(itemId).filter(x -> seller == null || x.getSellerId().equals(seller)).orElseThrow(() -> ApiException.notFound("ITEM_NOT_FOUND", "Stock record not found"));
            Page<Movement> p = movements.findByItemIdOrderByCreatedAtDesc(i.getId(), pr);
            return page(p, p.getContent().stream().map(m -> mv(m, i.getSku())).toList());
        }
        Page<Movement> p = movements.recent(seller, type == null ? "" : type, pr);
        Map<UUID, String> skus = items.findAllById(p.getContent().stream().map(Movement::getItemId).collect(Collectors.toSet())).stream().collect(Collectors.toMap(Item::getId, Item::getSku));
        return page(p, p.getContent().stream().map(m -> mv(m, skus.get(m.getItemId()))).toList());
    }

    static Map<String, Object> mv(Movement m, String sku) {
        Map<String, Object> x = new LinkedHashMap<>(); x.put("id", m.getId()); x.put("itemId", m.getItemId()); x.put("sku", sku); x.put("type", m.getMovementType()); x.put("quantity", m.getQuantity()); x.put("reference", m.getReference()); x.put("createdAt", m.getCreatedAt()); return x;
    }

    // ---- availability (public) -----------------------------------------------------------------------------------------------------
    public Map<String, Availability> availability(List<String> skus) {
        Map<String, Integer> sum = new HashMap<>();
        for (Item i : items.findBySkuInOrderBySkuAscWarehouseCodeAsc(skus.stream().map(s -> s.trim().toUpperCase()).toList())) sum.merge(i.getSku(), Math.max(i.available(), 0), Integer::sum);
        Map<String, Availability> out = new LinkedHashMap<>();
        for (String s : skus) { int a = sum.getOrDefault(s.trim().toUpperCase(), 0); out.put(s.trim().toUpperCase(), new Availability(Math.min(a, 99), a > 0)); } // never reveal exact large stock publicly
        return out;
    }

    // ---- reservations (called by cart/checkout/orders through the internal API) ------------------------------------------------------------
    /** All-or-nothing, idempotent per orderRef. */
    @Transactional
    public List<Map<String, Object>> reserve(String orderRef, List<Line> lines, Integer ttlMinutes) {
        if (lines == null || lines.isEmpty()) throw ApiException.badRequest("NO_LINES", "Nothing to reserve");
        List<Reservation> existing = reservations.findByOrderRef(orderRef);
        if (!existing.isEmpty()) { Map<UUID, Item> held = items.findAllById(existing.stream().map(Reservation::getItemId).toList()).stream().collect(Collectors.toMap(Item::getId, i -> i)); return existing.stream().map(r -> res(r, held.get(r.getItemId()))).toList(); }
        Map<String, Integer> merged = new TreeMap<>(); Map<String, List<String>> prefs = new HashMap<>();
        for (Line l : lines) {
            if (l.quantity() <= 0) throw ApiException.badRequest("INVALID_QUANTITY", "Quantities must be positive");
            String sku = l.sku().trim().toUpperCase(); merged.merge(sku, l.quantity(), Integer::sum);
            if (l.preferredWarehouses() != null && !l.preferredWarehouses().isEmpty()) prefs.putIfAbsent(sku, l.preferredWarehouses().stream().map(w -> w.trim().toUpperCase()).toList());
        }
        Instant exp = Instant.now().plus(ttlMinutes == null ? props.defaultReservationMinutes() : ttlMinutes, ChronoUnit.MINUTES);
        List<Map<String, Object>> out = new ArrayList<>(); List<String> short_ = new ArrayList<>();
        for (var e : merged.entrySet()) { // sorted SKUs: deterministic lock order prevents deadlocks between concurrent checkouts
            List<Item> cands = candidates(items.findBySkuInOrderBySkuAscWarehouseCodeAsc(List.of(e.getKey())), prefs.get(e.getKey()));
            Item hit = null;
            for (Item c : cands) if (items.reserve(c.getId(), e.getValue()) == 1) { hit = c; break; }
            if (hit == null) { short_.add(e.getKey()); continue; }
            Reservation r = new Reservation(); r.setId(UUID.randomUUID()); r.setItemId(hit.getId()); r.setOrderRef(orderRef); r.setQuantity(e.getValue()); r.setExpiresAt(exp); reservations.save(r);
            move(hit.getId(), "RESERVE", -e.getValue(), orderRef); out.add(res(r, hit));
            checkLowStock(hit.getId(), hit.available(), hit.getLowStockThreshold()); // customer orders lower available stock here
        }
        if (!short_.isEmpty()) throw new ApiException(org.springframework.http.HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", "Not enough stock for: " + String.join(", ", short_)); // rolls the whole transaction back
        return out;
    }

    /**
     * Order in which warehouses are tried for one SKU: the caller's preference first (nearest first, as planned by shipping-service), then every other
     * warehouse with the most free stock first. Each attempt is a guarded UPDATE, so when a concurrent checkout empties the nearest warehouse the
     * next one is used instead of failing, and stock can never be oversold.
     */
    static List<Item> candidates(List<Item> all, List<String> preferred) {
        List<Item> byStock = all.stream().sorted(Comparator.comparingInt(Item::available).reversed()).toList();
        if (preferred == null || preferred.isEmpty()) return byStock;
        List<Item> out = new ArrayList<>();
        for (String code : preferred) byStock.stream().filter(i -> i.getWarehouseCode().equalsIgnoreCase(code) && !out.contains(i)).findFirst().ifPresent(out::add);
        for (Item i : byStock) if (!out.contains(i)) out.add(i);
        return out;
    }

    Map<String, Object> res(Reservation r, Item item) { Map<String, Object> m = new LinkedHashMap<>(); m.put("reservationId", r.getId()); m.put("itemId", r.getItemId());
        if (item != null) { m.put("sku", item.getSku()); m.put("warehouseCode", item.getWarehouseCode()); } m.put("orderRef", r.getOrderRef()); m.put("quantity", r.getQuantity()); m.put("status", r.getStatus()); m.put("expiresAt", r.getExpiresAt()); return m; }

    /** Payment succeeded: keep the stock held without an expiry. */
    @Transactional
    public int confirm(String orderRef) {
        int n = 0; for (Reservation r : reservations.findByOrderRef(orderRef)) if ("ACTIVE".equals(r.getStatus()) && r.getExpiresAt() != null) { r.setExpiresAt(null); reservations.save(r); n++; }
        return n;
    }

    /** Order cancelled / payment failed / checkout abandoned. Idempotent. */
    @Transactional
    public int release(String orderRef, String status) {
        int n = 0;
        for (Reservation r : reservations.findByOrderRef(orderRef)) {
            if (!"ACTIVE".equals(r.getStatus())) continue;
            if (items.release(r.getItemId(), r.getQuantity()) != 1) { log.error("Reservation {} could not be released (counter mismatch)", r.getId()); continue; }
            r.setStatus(status); reservations.save(r); move(r.getItemId(), "RELEASE", r.getQuantity(), orderRef); n++;
        }
        return n;
    }

    /** Goods shipped: stock physically leaves. Idempotent. */
    @Transactional
    public int commit(String orderRef) {
        int n = 0;
        for (Reservation r : reservations.findByOrderRef(orderRef)) {
            if (!"ACTIVE".equals(r.getStatus())) continue;
            if (items.ship(r.getItemId(), r.getQuantity()) != 1) throw ApiException.conflict("COMMIT_FAILED", "Reserved stock is inconsistent for " + orderRef);
            r.setStatus("COMMITTED"); r.setExpiresAt(null); reservations.save(r); move(r.getItemId(), "SHIPMENT", -r.getQuantity(), orderRef); n++;
        }
        return n;
    }

    /** Returned goods go back on the shelf. */
    @Transactional
    public void restore(String sku, int qty, String reference) {
        List<Item> c = items.findBySkuInOrderBySkuAscWarehouseCodeAsc(List.of(sku.trim().toUpperCase()));
        if (c.isEmpty()) throw ApiException.notFound("SKU_NOT_FOUND", "Unknown SKU");
        Item i = c.get(0); items.adjust(i.getId(), qty); move(i.getId(), "RETURN", qty, reference);
    }

    @Scheduled(fixedDelay = 60_000)
    public void expireReservations() {
        for (Reservation r : reservations.expired(Instant.now())) {
            try { release(r.getOrderRef(), "EXPIRED"); log.info("Reservation for {} expired and was released", r.getOrderRef()); } catch (RuntimeException e) { log.error("Could not expire {}: {}", r.getOrderRef(), e.getMessage()); }
        }
    }
}
