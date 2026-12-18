package com.shop.shipping.delivery.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.*;
import com.shop.shipping.delivery.config.DeliveryProperties;
import com.shop.shipping.delivery.domain.DeliveryEntities.DeliveryEstimate;
import com.shop.shipping.delivery.repo.DeliveryEstimateRepository;
import com.shop.shipping.domain.Entities.Shipment;
import com.shop.shipping.domain.repo.EventRepository;
import com.shop.shipping.domain.repo.ItemRepository;
import com.shop.shipping.domain.repo.ShipmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

/**
 * Delivery-estimate snapshots: taken at checkout (QUOTED), bound to the order when OrderCreated arrives (CONFIRMED), and copied onto each
 * shipment when it is created. A stored snapshot is never recalculated, so later rule, holiday or stock changes cannot move a promised date.
 */
@Service
public class DeliverySnapshotService {
    private static final Logger log = LoggerFactory.getLogger(DeliverySnapshotService.class);

    private final DeliveryEstimationService estimator; private final DeliveryEstimateRepository estimates; private final ShipmentRepository shipments;
    private final ItemRepository shipmentItems; private final EventRepository events; private final InternalClient orders; private final InternalClient authz;
    private final ObjectMapper json; private final DeliveryProperties props; private final Clock clock;

    public DeliverySnapshotService(DeliveryEstimationService estimator, DeliveryEstimateRepository estimates, ShipmentRepository shipments, ItemRepository shipmentItems,
                                   EventRepository events, @Qualifier("orderClient") InternalClient orders, @Qualifier("authzClient") InternalClient authz,
                                   ObjectMapper json, DeliveryProperties props, Clock clock) {
        this.estimator = estimator; this.estimates = estimates; this.shipments = shipments; this.shipmentItems = shipmentItems; this.events = events;
        this.orders = orders; this.authz = authz; this.json = json; this.props = props; this.clock = clock;
    }

    // ------------------------------------------------------------------ checkout (internal API, called by cart-service)

    /** Step 1 of checkout: can these items reach this pincode, and which warehouses should be reserved from (nearest first)? Reserves nothing. */
    public DeliveryPlanResponse plan(String pincode, List<ItemRequest> items, String method) {
        DeliveryEstimationService.Result r = estimator.estimate(pincode, items.stream().map(i -> new DeliveryEstimationService.Item(i.sku(), i.quantity(), null)).toList(), method);
        return new DeliveryPlanResponse(r.response(), r.plan());
    }

    /**
     * Step 3 of checkout (after the reservation): the final estimate for the warehouses actually reserved, stored as the order's snapshot.
     * Idempotent per orderRef: a repeated call returns the stored snapshot; a confirmed or cancelled snapshot is never replaced.
     */
    @Transactional
    public QuoteResponse quote(QuoteRequest q) {
        Optional<DeliveryEstimate> existing = estimates.findByOrderRef(q.orderRef());
        if (existing.isPresent() && !DeliveryEstimate.QUOTED.equals(existing.get().getStatus())) return quoteView(existing.get(), true);
        Instant now = Instant.now(clock);
        EstimateResponse est = estimator.estimate(q.pincode(), q.items().stream().map(i -> new DeliveryEstimationService.Item(i.sku(), i.quantity(), i.warehouseCode())).toList(),
                q.shippingMethod(), now, null).response();
        if (!est.serviceable()) throw ApiException.conflict("DELIVERY_NOT_AVAILABLE", est.message());
        if (!est.deliverable()) {   // e.g. reserved in a warehouse whose location is not entered yet: checkout continues without a promise
            log.warn("delivery.quote.not_stored orderRef={} reason={}", q.orderRef(), est.message());
            return new QuoteResponse(null, q.orderRef(), "NOT_STORED", false, est);
        }
        DeliveryEstimate e = existing.orElseGet(DeliveryEstimate::new);
        if (e.getOrderRef() == null) e.setOrderRef(q.orderRef());
        e.setUserId(q.userId()); e.setPincode(est.pincode()); e.setDestinationState(est.destination() == null ? null : est.destination().state());
        e.setShippingMethod(est.shippingMethod()); e.setOrderPlacedAt(now); e.setEstimatedDeliveryStart(est.estimatedDeliveryStart()); e.setEstimatedDeliveryEnd(est.estimatedDeliveryEnd());
        e.setMaxDistanceKm(est.deliveryEstimates().stream().map(LineEstimate::distanceKm).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(java.math.BigDecimal.ZERO));
        e.setSplitShipment(est.splitShipment()); e.setDistanceBasis(est.distanceBasis()); e.setSnapshot(write(est));
        try { e = estimates.saveAndFlush(e); }
        catch (DataIntegrityViolationException race) { return quoteView(estimates.findByOrderRef(q.orderRef()).orElseThrow(), true); }   // a concurrent duplicate call stored it first
        log.info("delivery.quote.stored orderRef={} pincode={} start={} end={} split={}", e.getOrderRef(), e.getPincode(), e.getEstimatedDeliveryStart(), e.getEstimatedDeliveryEnd(), e.isSplitShipment());
        return quoteView(e, true);
    }

    QuoteResponse quoteView(DeliveryEstimate e, boolean stored) { return new QuoteResponse(e.getId(), e.getOrderRef(), e.getStatus(), stored, read(e.getSnapshot())); }

    // ------------------------------------------------------------------ order lifecycle (Kafka consumer, with a lazy fallback in details())

    @Transactional
    public void confirm(String orderNumber, UUID orderId) {
        estimates.findByOrderRef(orderNumber).ifPresentOrElse(e -> {
            if (DeliveryEstimate.CANCELLED.equals(e.getStatus()) || DeliveryEstimate.CONFIRMED.equals(e.getStatus()) && orderId.equals(e.getOrderId())) return;
            e.setOrderId(orderId); e.setStatus(DeliveryEstimate.CONFIRMED); e.setConfirmedAt(Instant.now(clock)); estimates.save(e);
            log.info("delivery.estimate.confirmed orderRef={} orderId={}", orderNumber, orderId);
        }, () -> log.info("delivery.estimate.absent orderRef={} (order placed without a snapshot)", orderNumber));
    }

    @Transactional
    public void cancel(String orderNumber) {
        estimates.findByOrderRef(orderNumber).filter(e -> !DeliveryEstimate.CANCELLED.equals(e.getStatus())).ifPresent(e -> { e.setStatus(DeliveryEstimate.CANCELLED); estimates.save(e); });
    }

    @Scheduled(fixedDelay = 15 * 60_000L, initialDelay = 120_000L)
    public void expireStaleQuotes() {
        int n = estimates.expireQuotesBefore(Instant.now(clock).minus(Duration.ofHours(props.quoteExpiryHours())));
        if (n > 0) log.info("delivery.quotes.expired count={}", n);
    }

    // ------------------------------------------------------------------ shipment creation

    /** Copies the promised window for this seller's SKUs onto a new shipment. False when the order has no snapshot (the caller keeps its old rule). */
    public boolean applyToShipment(Shipment s, Collection<String> skus) {
        Optional<DeliveryEstimate> e = estimates.findByOrderRef(s.getOrderNumber()).filter(x -> !DeliveryEstimate.CANCELLED.equals(x.getStatus()));
        if (e.isEmpty()) return false;
        EstimateResponse snap = read(e.get().getSnapshot());
        Set<String> wanted = new HashSet<>(); skus.forEach(k -> wanted.add(k.toUpperCase()));
        List<LineEstimate> mine = snap.deliveryEstimates().stream().filter(l -> wanted.contains(l.sku().toUpperCase()) && l.estimatedDeliveryEnd() != null).toList();
        LocalDate start = mine.stream().map(LineEstimate::estimatedDeliveryStart).max(Comparator.naturalOrder()).orElse(e.get().getEstimatedDeliveryStart());
        LocalDate end = mine.stream().map(LineEstimate::estimatedDeliveryEnd).max(Comparator.naturalOrder()).orElse(e.get().getEstimatedDeliveryEnd());
        s.setDeliveryEstimateId(e.get().getId()); s.setEstimatedDeliveryStart(start); s.setEstimatedDelivery(end);
        return true;
    }

    // ------------------------------------------------------------------ order APIs (customer owner, or admin)

    /** API 5: the promised window (snapshot), and each shipment's own dates and tracking. */
    @Transactional
    public DeliveryDetailsResponse details(AuthUser u, UUID orderId) {
        JsonNode view = order(u, orderId); JsonNode o = view.get("order");
        String orderNumber = o.get("orderNumber").asText();
        Optional<DeliveryEstimate> est = estimates.findFirstByOrderIdOrderByCreatedAtDesc(orderId).or(() -> estimates.findByOrderRef(orderNumber));
        est.filter(e -> e.getOrderId() == null).ifPresent(e -> confirm(orderNumber, orderId));   // OrderCreated not consumed yet: bind now
        List<ShipmentDetail> ships = shipments.findByOrderIdOrderByCreatedAtAsc(orderId).stream().map(s -> new ShipmentDetail(s.getId(), s.getCarrier(), s.getTrackingNumber(), s.getStatus(),
                s.getEstimatedDeliveryStart(), s.getEstimatedDelivery(), s.getDeliveredAt(),
                shipmentItems.findByShipmentId(s.getId()).stream().map(i -> new ShipmentItemView(i.getSku(), i.getTitle(), i.getQuantity())).toList(),
                events.findByShipmentIdOrderByCreatedAtAsc(s.getId()).stream().map(ev -> new TrackingEventView(ev.getStatus(), ev.getNote(), ev.getLocation(), ev.getCreatedAt())).toList())).toList();
        String pincode = view.path("address").path("postalCode").asText(est.map(DeliveryEstimate::getPincode).orElse(null));
        return est.map(e -> new DeliveryDetailsResponse(orderId, orderNumber, pincode, e.getStatus(), e.getEstimatedDeliveryStart(), e.getEstimatedDeliveryEnd(), e.isSplitShipment(),
                        e.getOrderPlacedAt(), read(e.getSnapshot()), ships))
                .orElseGet(() -> new DeliveryDetailsResponse(orderId, orderNumber, pincode, null, null, ships.stream().map(ShipmentDetail::estimatedDelivery).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null),
                        ships.size() > 1, null, null, ships));
    }

    /**
     * API 4: recalculates the order's delivery estimate with today's rules, calendar and stock - for comparison or support; the stored promise
     * is not changed. Items keep the warehouse recorded in the snapshot (their stock is already reserved there).
     */
    public EstimateResponse recalculateForOrder(AuthUser u, UUID orderId, String method) {
        JsonNode view = order(u, orderId); JsonNode o = view.get("order");
        String pincode = view.path("address").path("postalCode").asText("");
        if (pincode.isBlank()) throw ApiException.conflict("ORDER_HAS_NO_ADDRESS", "This order has no delivery address");
        Map<String, String> held = new HashMap<>();
        estimates.findByOrderRef(o.get("orderNumber").asText()).ifPresent(e -> read(e.getSnapshot()).deliveryEstimates().stream()
                .filter(l -> l.warehouseCode() != null).forEach(l -> held.put(l.sku().toUpperCase(), l.warehouseCode())));
        List<DeliveryEstimationService.Item> items = new ArrayList<>();
        for (JsonNode i : view.withArray("items")) { String sku = i.get("sku").asText().toUpperCase(); items.add(new DeliveryEstimationService.Item(sku, i.get("quantity").asInt(), held.get(sku))); }
        if (items.isEmpty()) throw ApiException.conflict("ORDER_HAS_NO_ITEMS", "This order has no items");
        return estimator.estimate(pincode, items, method, Instant.now(clock), null).response();
    }

    record Decision(boolean allowed, String reason, String policy) {}

    /** The order as order-service sees it; customers only their own, administrators with VIEW_ORDERS. Unknown and foreign orders look the same (404). */
    JsonNode order(AuthUser u, UUID orderId) {
        if (u == null) throw ApiException.unauthorized("AUTH_REQUIRED", "Sign in to see delivery details");
        JsonNode view;
        try { view = orders.get("/api/internal/orders/" + orderId, JsonNode.class); }
        catch (ApiException e) { if (e.status().is4xxClientError()) throw ApiException.notFound("ORDER_NOT_FOUND", "Order not found"); throw e; }
        boolean admin = "ADMIN".equals(u.userType()) || "SUPER_ADMIN".equals(u.userType());
        if (admin) {
            Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "VIEW_ORDERS", "context", Map.of("request.method", "GET")), Decision.class);
            if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the VIEW_ORDERS permission");
        } else if (!"CUSTOMER".equals(u.userType()) || !u.userId().toString().equals(view.get("order").get("userId").asText())) {
            throw ApiException.notFound("ORDER_NOT_FOUND", "Order not found");
        }
        return view;
    }

    String write(EstimateResponse r) { try { return json.writeValueAsString(r); } catch (Exception e) { throw new IllegalStateException("Cannot serialise the delivery estimate", e); } }
    EstimateResponse read(String s) { try { return json.readValue(s, EstimateResponse.class); } catch (Exception e) { throw new IllegalStateException("Stored delivery estimate is unreadable", e); } }
}
