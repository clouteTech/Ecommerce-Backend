package com.shop.shipping.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.shipping.config.AppProps;
import com.shop.shipping.domain.Entities.*;
import com.shop.shipping.domain.repo.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@Service
public class ShippingService {
    static final Map<String, List<String>> NEXT = Map.of(
            "CREATED", List.of("PICKED_UP"), "PICKED_UP", List.of("IN_TRANSIT"), "IN_TRANSIT", List.of("OUT_FOR_DELIVERY"),
            "OUT_FOR_DELIVERY", List.of("DELIVERED", "FAILED_ATTEMPT"), "FAILED_ATTEMPT", List.of("OUT_FOR_DELIVERY", "RETURNED_TO_SELLER"));
    private static final SecureRandom RNG = new SecureRandom();

    private final CarrierRepository carriers; private final ShipmentRepository shipments; private final ItemRepository items; private final EventRepository events; private final AttemptRepository attempts;
    private final InternalClient authz, orders, seller; private final AppProps props; private final JdbcTemplate jdbc; private final TransactionTemplate tx;
    private final com.shop.shipping.delivery.service.DeliverySnapshotService deliverySnapshots;

    public ShippingService(CarrierRepository carriers, ShipmentRepository shipments, ItemRepository items, EventRepository events, AttemptRepository attempts, @Qualifier("authzClient") InternalClient authz,
                           @Qualifier("orderClient") InternalClient orders, @Qualifier("sellerClient") InternalClient seller, AppProps props, JdbcTemplate jdbc, TransactionTemplate tx,
                           com.shop.shipping.delivery.service.DeliverySnapshotService deliverySnapshots) {
        this.deliverySnapshots = deliverySnapshots;
        this.carriers = carriers; this.shipments = shipments; this.items = items; this.events = events; this.attempts = attempts; this.authz = authz; this.orders = orders; this.seller = seller; this.props = props; this.jdbc = jdbc; this.tx = tx;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    record SellerRef(UUID sellerId) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}
    public record ShipmentView(Shipment shipment, List<Item> items, List<Event> events, List<Attempt> attempts) {}

    void require(AuthUser u, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", Map.of("request.method", "GET")), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }
    String sellerId(AuthUser u) { require(u, "MANAGE_OWN_ORDERS"); return seller.get("/api/internal/seller/by-user/" + u.userId(), SellerRef.class).sellerId().toString(); }
    void outbox(UUID id, String type, String payload) { jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, type, payload); }

    ShipmentView view(Shipment s) { return new ShipmentView(s, items.findByShipmentId(s.getId()), events.findByShipmentIdOrderByCreatedAtAsc(s.getId()), attempts.findByShipmentIdOrderByAttemptNoAsc(s.getId())); }
    void event(UUID sid, String status, String note, String location) { Event e = new Event(); e.setId(UUID.randomUUID()); e.setShipmentId(sid); e.setStatus(status); e.setNote(note); e.setLocation(location); events.save(e); }

    // ---- seller ----
    public ShipmentView create(AuthUser u, UUID fulfilmentId, String carrierCode) {
        String sid = sellerId(u);
        JsonNode f = orders.get("/api/internal/orders/fulfilments/" + fulfilmentId, JsonNode.class);
        JsonNode ful = f.get("fulfilment");
        if (!sid.equals(ful.get("sellerId").asText())) throw ApiException.notFound("FULFILMENT_NOT_FOUND", "Order not found");
        if (!"PACKED".equals(ful.get("status").asText())) throw ApiException.conflict("NOT_PACKED", "Mark the order as packed before creating a shipment (currently " + ful.get("status").asText().toLowerCase() + ")");
        if (!List.of("CONFIRMED", "PROCESSING").contains(f.get("orderStatus").asText())) throw ApiException.conflict("ORDER_NOT_ACTIVE", "This order is " + f.get("orderStatus").asText().toLowerCase());
        if (shipments.findByFulfilmentId(fulfilmentId).isPresent()) throw ApiException.conflict("SHIPMENT_EXISTS", "A shipment already exists for this order");
        Carrier c = carriers.findByCodeAndActiveTrue(carrierCode.toUpperCase()).orElseThrow(() -> ApiException.badRequest("CARRIER_INVALID", "Choose an active carrier"));
        Shipment s = new Shipment(); s.setId(UUID.randomUUID()); s.setFulfilmentId(fulfilmentId); s.setOrderId(UUID.fromString(ful.get("orderId").asText())); s.setSellerId(sid); s.setCarrier(c.getCode());
        s.setTrackingNumber(c.getTrackingPrefix() + String.format("%010d", Math.abs(RNG.nextLong() % 10_000_000_000L))); s.setShippingCost(new BigDecimal(ful.get("shippingFee").asText())); s.setEstimatedDelivery(LocalDate.now().plusDays(c.getEstDays())); s.setOrderNumber(f.get("orderNumber").asText());
        // the window promised at checkout (snapshot) replaces the carrier's generic estimate; orders without a snapshot keep the old rule
        List<String> skus = new ArrayList<>(); for (JsonNode i : f.get("items")) skus.add(i.get("sku").asText());
        deliverySnapshots.applyToShipment(s, skus);
        tx.executeWithoutResult(st -> {
            shipments.saveAndFlush(s);
            for (JsonNode i : f.get("items")) { Item it = new Item(); it.setId(UUID.randomUUID()); it.setShipmentId(s.getId()); it.setOrderItemId(UUID.fromString(i.get("id").asText())); it.setSku(i.get("sku").asText()); it.setTitle(i.get("title").asText()); it.setQuantity(i.get("quantity").asInt()); items.save(it); }
            event(s.getId(), "CREATED", "Shipment created with " + c.getName(), null);
            orders.post("/api/internal/orders/fulfilments/" + fulfilmentId + "/status", Map.of("status", "SHIPPED"), Object.class); // also commits the stock; a failure here rolls the shipment back
            outbox(s.getId(), "ShipmentCreated", "{\"shipmentId\":\"" + s.getId() + "\",\"orderId\":\"" + s.getOrderId() + "\",\"tracking\":\"" + s.getTrackingNumber() + "\"}");
        });
        return view(s);
    }

    public record EventInput(String status, String location, String note) {}

    /** Carrier progress. In this build the seller (acting as the carrier's hand-off) or a carrier integration calls this; every step is validated. */
    public ShipmentView advance(AuthUser u, UUID shipmentId, EventInput in) {
        Shipment s = shipments.findById(shipmentId).filter(x -> x.getSellerId().equals(sellerId(u))).orElseThrow(() -> ApiException.notFound("SHIPMENT_NOT_FOUND", "Shipment not found"));
        return move(s, in);
    }

    ShipmentView move(Shipment s, EventInput in) {
        if (!NEXT.getOrDefault(s.getStatus(), List.of()).contains(in.status())) throw ApiException.conflict("INVALID_TRANSITION", "A shipment that is " + s.getStatus().toLowerCase().replace('_', ' ') + " cannot move to " + in.status().toLowerCase().replace('_', ' '));
        String target = in.status(); int attemptNo = attempts.findByShipmentIdOrderByAttemptNoAsc(s.getId()).size() + 1;
        tx.executeWithoutResult(st -> {
            Shipment x = shipments.findById(s.getId()).orElseThrow(); x.setStatus(target);
            if ("DELIVERED".equals(target) || "FAILED_ATTEMPT".equals(target)) { Attempt a = new Attempt(); a.setId(UUID.randomUUID()); a.setShipmentId(x.getId()); a.setAttemptNo(attemptNo); a.setOutcome("DELIVERED".equals(target) ? "DELIVERED" : "FAILED"); a.setNote(in.note()); attempts.save(a); }
            if ("DELIVERED".equals(target)) { x.setDeliveredAt(Instant.now()); }
            shipments.save(x);
            event(x.getId(), target, in.note() == null || in.note().isBlank() ? target.toLowerCase().replace('_', ' ') : in.note().trim(), in.location());
            if ("DELIVERED".equals(target)) { orders.post("/api/internal/orders/fulfilments/" + x.getFulfilmentId() + "/status", Map.of("status", "DELIVERED"), Object.class); outbox(x.getId(), "ShipmentDelivered", "{\"shipmentId\":\"" + x.getId() + "\",\"orderId\":\"" + x.getOrderId() + "\"}"); }
            if ("FAILED_ATTEMPT".equals(target) && attemptNo >= props.maxDeliveryAttempts()) { x.setStatus("RETURNED_TO_SELLER"); shipments.save(x); event(x.getId(), "RETURNED_TO_SELLER", "Delivery failed " + attemptNo + " times; parcel is returning to the seller", in.location()); outbox(x.getId(), "ShipmentReturnedToSeller", "{\"shipmentId\":\"" + x.getId() + "\",\"orderId\":\"" + x.getOrderId() + "\"}"); }
        });
        return view(shipments.findById(s.getId()).orElseThrow());
    }

    public PageResult<Shipment> sellerList(AuthUser u, int page, int size) {
        Page<Shipment> p = shipments.findBySellerIdOrderByCreatedAtDesc(sellerId(u), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50)));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }
    public ShipmentView sellerOne(AuthUser u, UUID id) { String sid = sellerId(u); return view(shipments.findById(id).filter(s -> s.getSellerId().equals(sid)).orElseThrow(() -> ApiException.notFound("SHIPMENT_NOT_FOUND", "Shipment not found"))); }
    public List<Carrier> activeCarriers() { return carriers.findAllByOrderByNameAsc().stream().filter(Carrier::isActive).toList(); }

    // ---- customer / public ----
    public List<ShipmentView> forCustomerOrder(AuthUser u, UUID orderId) {
        JsonNode o = orders.get("/api/internal/orders/" + orderId, JsonNode.class).get("order");
        if (!u.userId().toString().equals(o.get("userId").asText())) throw ApiException.notFound("ORDER_NOT_FOUND", "Order not found");
        return shipments.findByOrderIdOrderByCreatedAtAsc(orderId).stream().map(this::view).toList();
    }

    /** Anyone with the tracking number may see progress; no personal data is returned. */
    public Map<String, Object> track(String number) {
        Shipment s = shipments.findByTrackingNumber(number.trim().toUpperCase()).orElseThrow(() -> ApiException.notFound("TRACKING_NOT_FOUND", "No shipment has this tracking number"));
        Map<String, Object> m = new LinkedHashMap<>(); m.put("trackingNumber", s.getTrackingNumber()); m.put("carrier", s.getCarrier()); m.put("status", s.getStatus()); m.put("estimatedDelivery", s.getEstimatedDelivery());
        m.put("events", events.findByShipmentIdOrderByCreatedAtAsc(s.getId()).stream().map(e -> Map.of("status", e.getStatus(), "note", e.getNote(), "location", Optional.ofNullable(e.getLocation()).orElse(""), "at", e.getCreatedAt())).toList()); return m;
    }

    // ---- admin ----
    public PageResult<Shipment> adminList(AuthUser u, String status, String seller, String q, int page, int size) {
        require(u, "VIEW_ORDERS");
        Page<Shipment> p = shipments.search(status == null ? "" : status, seller == null ? "" : seller, q == null ? "" : q.trim(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), Sort.by("createdAt").descending()));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }
    public ShipmentView adminOne(AuthUser u, UUID id) { require(u, "VIEW_ORDERS"); return view(shipments.findById(id).orElseThrow(() -> ApiException.notFound("SHIPMENT_NOT_FOUND", "Shipment not found"))); }
    public Map<String, Long> stats(AuthUser u) { require(u, "VIEW_ORDERS"); Map<String, Long> m = new LinkedHashMap<>(); for (String s : List.of("CREATED", "PICKED_UP", "IN_TRANSIT", "OUT_FOR_DELIVERY", "DELIVERED", "FAILED_ATTEMPT", "RETURNED_TO_SELLER")) m.put(s.toLowerCase(), shipments.countByStatus(s)); return m; }

    // ---- carriers (platform configuration) ----
    void requireConfig(AuthUser u) { Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "MANAGE_PLATFORM_CONFIG", "context", Map.of()), Decision.class); if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_PLATFORM_CONFIG permission"); }
    public List<Carrier> allCarriers(AuthUser u) { require(u, "VIEW_ORDERS"); return carriers.findAllByOrderByNameAsc(); }
    public Carrier createCarrier(AuthUser u, String code, String name, String prefix, int days) {
        requireConfig(u); String c = code.toUpperCase(); if (carriers.findByCode(c).isPresent()) throw ApiException.conflict("CARRIER_EXISTS", "A carrier with this code already exists");
        Carrier x = new Carrier(); x.setId(UUID.randomUUID()); x.setCode(c); x.setName(name.trim()); x.setTrackingPrefix(prefix.toUpperCase()); x.setEstDays(days); return carriers.save(x);
    }
    public Carrier updateCarrier(AuthUser u, UUID id, boolean active, Integer days) {
        requireConfig(u); Carrier c = carriers.findById(id).orElseThrow(() -> ApiException.notFound("CARRIER_NOT_FOUND", "Carrier not found"));
        if (!active && carriers.findAllByOrderByNameAsc().stream().filter(x -> x.isActive() && !x.getId().equals(id)).findAny().isEmpty()) throw ApiException.conflict("LAST_CARRIER", "At least one carrier must stay active");
        c.setActive(active); if (days != null) c.setEstDays(days); return carriers.save(c);
    }
}
