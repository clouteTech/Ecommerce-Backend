package com.shop.order.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.order.config.AppProps;
import com.shop.order.domain.Entities.*;
import com.shop.order.domain.repo.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    static final List<String> SELLER_STEPS = List.of("PENDING", "PROCESSING", "PACKED", "SHIPPED", "DELIVERED");

    private final com.shop.common.client.ConfigLookup config; private final OrderRepository orders; private final ItemRepository items; private final AddressRepository addresses; private final FulfilmentRepository fulfilments;
    private final FulfilmentItemRepository fItems; private final HistoryRepository history;
    private final InternalClient authz, cart, inventory, pricing, payment, seller; private final AppProps props; private final ObjectMapper json; private final JdbcTemplate jdbc; private final TransactionTemplate tx;

    public OrderService(OrderRepository orders, ItemRepository items, AddressRepository addresses, FulfilmentRepository fulfilments, FulfilmentItemRepository fItems, HistoryRepository history,
                        @Qualifier("authzClient") InternalClient authz, @Qualifier("cartClient") InternalClient cart, @Qualifier("inventoryClient") InternalClient inventory, @Qualifier("pricingClient") InternalClient pricing,
                        @Qualifier("paymentClient") InternalClient payment, @Qualifier("sellerClient") InternalClient seller, AppProps props, ObjectMapper json, JdbcTemplate jdbc, TransactionTemplate tx, com.shop.common.client.ConfigLookup config) {
        this.config = config;
        this.orders = orders; this.items = items; this.addresses = addresses; this.fulfilments = fulfilments; this.fItems = fItems; this.history = history;
        this.authz = authz; this.cart = cart; this.inventory = inventory; this.pricing = pricing; this.payment = payment; this.seller = seller; this.props = props; this.json = json; this.jdbc = jdbc; this.tx = tx;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    record SellerRef(UUID sellerId) {}
    void require(AuthUser u, String permission, Map<String, Object> ctx) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", ctx), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }
    static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }

    // ---- views ----
    public record FulfilmentView(Fulfilment fulfilment, List<Map<String, Object>> items) {}
    public record TaxPart(String taxClass, BigDecimal ratePercent, BigDecimal taxableIncludingTax, BigDecimal tax) {}
    public record OrderView(Order order, List<Item> items, Address address, List<FulfilmentView> fulfilments, List<History> history, List<TaxPart> taxBreakdown) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}
    public record SellerOrderView(Fulfilment fulfilment, String orderNumber, String orderStatus, String paymentStatus, Address address, List<Item> items, Instant orderedAt) {}

    /** Tax grouped by class and rate, from the rates stored on the lines. */
    static List<TaxPart> taxBreakdown(List<Item> its) {
        Map<String, TaxPart> m = new LinkedHashMap<>();
        for (Item i : its) m.merge(i.getTaxClass() + "|" + i.getTaxRate().toPlainString(), new TaxPart(i.getTaxClass(), i.getTaxRate(), i.getLineTotal(), i.getTaxAmount()), (a, b) -> new TaxPart(a.taxClass(), a.ratePercent(), a.taxableIncludingTax().add(b.taxableIncludingTax()), a.tax().add(b.tax())));
        return new ArrayList<>(m.values());
    }

    OrderView view(Order o) {
        List<Item> its = items.findByOrderIdOrderBySkuAsc(o.getId()); Map<UUID, Item> byId = its.stream().collect(Collectors.toMap(Item::getId, i -> i));
        List<Fulfilment> fs = fulfilments.findByOrderId(o.getId()); Map<UUID, List<FulfilmentItem>> fi = fItems.findByFulfilmentIdIn(fs.stream().map(Fulfilment::getId).toList()).stream().collect(Collectors.groupingBy(FulfilmentItem::getFulfilmentId));
        List<FulfilmentView> fv = fs.stream().map(f -> new FulfilmentView(f, fi.getOrDefault(f.getId(), List.of()).stream().map(x -> { Item i = byId.get(x.getOrderItemId()); Map<String, Object> m = new LinkedHashMap<>(); m.put("sku", i.getSku()); m.put("title", i.getTitle()); m.put("quantity", x.getQuantity()); return m; }).toList())).toList();
        return new OrderView(o, its, addresses.findByOrderId(o.getId()).orElse(null), fv, history.findByOrderIdOrderByCreatedAtAsc(o.getId()), taxBreakdown(its));
    }

    void hist(UUID orderId, String from, String to, String reason, String actor) {
        History h = new History(); h.setId(UUID.randomUUID()); h.setOrderId(orderId); h.setFromStatus(from); h.setToStatus(to); h.setReason(reason.length() > 300 ? reason.substring(0, 300) : reason); h.setActor(actor); history.save(h);
    }
    /** Every order event carries who and what it is about, so consumers (notifications, audit) need no extra lookups. */
    void outbox(UUID id, String type, String payload) {
        try {
            com.fasterxml.jackson.databind.node.ObjectNode n = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(payload);
            orders.findById(id).ifPresent(o -> { n.put("userId", o.getUserId().toString()); n.put("orderNumber", o.getOrderNumber()); n.put("total", o.getTotal()); n.put("status", o.getStatus()); n.put("paymentMethod", o.getPaymentMethod()); var arr = n.putArray("sellerIds"); fulfilments.findByOrderId(o.getId()).forEach(f -> arr.add(f.getSellerId())); });
            payload = json.writeValueAsString(n);
        } catch (Exception ignored) { /* keep the original payload */ }
        jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, type, payload); }

    // ---- create ----
    public OrderView create(AuthUser u, UUID checkoutId, String method) {
        require(u, "PLACE_ORDER", Map.of());
        Order existing = orders.findByCheckoutId(checkoutId).orElse(null);
        if (existing != null) { if (!existing.getUserId().equals(u.userId())) throw ApiException.notFound("CHECKOUT_NOT_FOUND", "Checkout not found"); completeCart(existing); return view(existing); }
        JsonNode co = cart.get("/api/internal/cart/checkout/" + checkoutId, JsonNode.class);
        JsonNode s = co.get("snapshot");
        if (!u.userId().toString().equals(s.get("userId").asText())) throw ApiException.notFound("CHECKOUT_NOT_FOUND", "Checkout not found");
        if (!"OPEN".equals(co.get("status").asText())) throw ApiException.conflict("CHECKOUT_" + co.get("status").asText(), "This checkout is " + co.get("status").asText().toLowerCase() + "; please start again from your cart");
        if (Instant.parse(co.get("expiresAt").asText()).isBefore(Instant.now())) throw ApiException.conflict("CHECKOUT_EXPIRED", "This checkout has expired; please start again from your cart");
        String orderNumber = s.get("orderRef").asText(); String coupon = s.hasNonNull("couponCode") ? s.get("couponCode").asText() : null;
        BigDecimal couponDiscount = new BigDecimal(s.get("couponDiscount").asText());
        if (coupon != null && couponDiscount.signum() > 0) {
            try { pricing.post("/api/internal/pricing/redeem", Map.of("couponCode", coupon, "userId", u.userId(), "orderRef", orderNumber, "amount", couponDiscount), Object.class); }
            catch (ApiException e) { try { cart.post("/api/internal/cart/checkout/" + checkoutId + "/cancel", null, Object.class); } catch (RuntimeException ignore) { } throw e; }
        }
        Order o;
        try { o = tx.execute(st -> build(u, checkoutId, s, orderNumber, coupon, method)); }
        catch (RuntimeException e) { if (coupon != null) try { pricing.post("/api/internal/pricing/reverse", Map.of("orderRef", orderNumber), Object.class); } catch (RuntimeException ignore) { } throw e; }
        completeCart(o);
        if ("COD".equals(method)) try { inventory.post("/api/internal/inventory/confirm", Map.of("orderRef", orderNumber), Object.class); } catch (RuntimeException e) { log.error("Could not confirm stock for {}: {}", orderNumber, e.getMessage()); }
        return view(o);
    }

    void completeCart(Order o) { try { cart.post("/api/internal/cart/checkout/" + o.getCheckoutId() + "/complete", null, Object.class); } catch (RuntimeException e) { log.warn("Cart checkout {} not marked complete yet: {}", o.getCheckoutId(), e.getMessage()); } }

    /** Tax rates in force for the delivery state, per tax class used in the checkout. A tax-service outage falls back to the configured default rate. */
    Map<String, BigDecimal> taxRates(JsonNode s) {
        try {
            Set<String> classes = new LinkedHashSet<>(); for (JsonNode l : s.get("lines")) classes.add(l.hasNonNull("taxClass") ? l.get("taxClass").asText() : "STANDARD");
            String state = java.net.URLEncoder.encode(s.get("address").get("state").asText(), java.nio.charset.StandardCharsets.UTF_8);
            JsonNode r = pricing.get("/api/internal/pricing/tax/rates?country=IN&state=" + state + "&classes=" + String.join(",", classes), JsonNode.class);
            Map<String, BigDecimal> m = new HashMap<>(); r.fields().forEachRemaining(e -> m.put(e.getKey(), new BigDecimal(e.getValue().asText()))); return m;
        } catch (RuntimeException e) { log.warn("Tax rates unavailable, using the default rate: {}", e.getMessage()); return Map.of(); }
    }

    Order build(AuthUser u, UUID checkoutId, JsonNode s, String orderNumber, String coupon, String method) {
        Order o = new Order(); o.setId(UUID.randomUUID()); o.setOrderNumber(orderNumber); o.setUserId(u.userId()); o.setCheckoutId(checkoutId); o.setCouponCode(coupon); o.setPaymentMethod(method);
        o.setStatus("COD".equals(method) ? "CONFIRMED" : "PENDING_PAYMENT"); o.setPaymentStatus("COD".equals(method) ? "COD_DUE" : "PENDING");
        BigDecimal sub = new BigDecimal(s.get("subtotal").asText()), promo = new BigDecimal(s.get("promotionDiscount").asText()), coup = new BigDecimal(s.get("couponDiscount").asText()), ship = new BigDecimal(s.get("shipping").asText()), total = new BigDecimal(s.get("total").asText());
        o.setSubtotal(sub); o.setDiscountTotal(money(promo.add(coup))); o.setShippingTotal(ship); o.setTotal(total);
        BigDecimal gst = config.decimal("tax.gst_percent", props.taxRatePercent());   // only used if the tax service cannot answer
        Map<String, BigDecimal> rates = taxRates(s);
        List<Item> its = new ArrayList<>(); BigDecimal tax = BigDecimal.ZERO; Map<String, List<Item>> bySeller = new LinkedHashMap<>();
        for (JsonNode l : s.get("lines")) {
            Item i = new Item(); i.setId(UUID.randomUUID()); i.setOrderId(o.getId()); i.setSku(l.get("sku").asText()); i.setProductId(l.get("productId").asText()); i.setSellerId(l.get("sellerId").asText());
            i.setTitle(l.get("productTitle").asText()); i.setQuantity(l.get("quantity").asInt()); i.setUnitPrice(new BigDecimal(l.get("unitPrice").asText())); i.setLineTotal(new BigDecimal(l.get("lineTotal").asText()));
            BigDecimal disc = new BigDecimal(l.get("promoDiscountPerUnit").asText()).multiply(BigDecimal.valueOf(i.getQuantity())).add(new BigDecimal(l.get("couponShare").asText())); i.setDiscountAmount(money(disc));
            String cls = l.hasNonNull("taxClass") ? l.get("taxClass").asText() : "STANDARD"; BigDecimal rate = rates.getOrDefault(cls, gst);
            i.setTaxClass(cls); i.setTaxRate(rate.setScale(2, RoundingMode.HALF_UP));
            i.setTaxAmount(money(i.getLineTotal().multiply(rate).divide(HUNDRED.add(rate), 6, RoundingMode.HALF_UP))); i.setImageId(l.hasNonNull("imageId") ? l.get("imageId").asText() : null);
            tax = tax.add(i.getTaxAmount()); its.add(i); bySeller.computeIfAbsent(i.getSellerId(), k -> new ArrayList<>()).add(i);
        }
        o.setTaxTotal(money(tax));
        orders.saveAndFlush(o); items.saveAll(its);
        JsonNode a = s.get("address"); Address ad = new Address(); ad.setId(UUID.randomUUID()); ad.setOrderId(o.getId()); ad.setRecipientName(a.get("recipientName").asText()); ad.setPhone(a.get("phone").asText()); ad.setLine1(a.get("line1").asText());
        ad.setLine2(a.hasNonNull("line2") ? a.get("line2").asText() : null); ad.setCity(a.get("city").asText()); ad.setState(a.get("state").asText()); ad.setPostalCode(a.get("postalCode").asText()); addresses.save(ad);
        BigDecimal goods = its.stream().map(Item::getLineTotal).reduce(BigDecimal.ZERO, BigDecimal::add), shipLeft = ship; int n = 0;
        for (var e : bySeller.entrySet()) { // shipping is split in proportion to each seller's goods; the last seller takes the rounding remainder
            n++; BigDecimal sellerGoods = e.getValue().stream().map(Item::getLineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal fee = n == bySeller.size() ? shipLeft : (goods.signum() == 0 ? BigDecimal.ZERO : money(ship.multiply(sellerGoods).divide(goods, 6, RoundingMode.HALF_UP))); shipLeft = shipLeft.subtract(fee);
            Fulfilment f = new Fulfilment(); f.setId(UUID.randomUUID()); f.setOrderId(o.getId()); f.setSellerId(e.getKey()); f.setSubtotal(sellerGoods); f.setShippingFee(fee); fulfilments.save(f);
            for (Item i : e.getValue()) { FulfilmentItem fi = new FulfilmentItem(); fi.setId(UUID.randomUUID()); fi.setFulfilmentId(f.getId()); fi.setOrderItemId(i.getId()); fi.setQuantity(i.getQuantity()); fItems.save(fi); }
        }
        hist(o.getId(), null, o.getStatus(), "Order placed (" + method + ")", "customer");
        outbox(o.getId(), "OrderCreated", "{\"orderId\":\"" + o.getId() + "\",\"orderNumber\":\"" + orderNumber + "\",\"total\":" + total.toPlainString() + "}");
        return o;
    }

    // ---- payment result (from payment-service) ----
    public OrderView paymentResult(UUID orderId, String status, String paymentId) {
        Order o = orders.findById(orderId).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));
        if ("SUCCESS".equals(status)) {
            if ("PAID".equals(o.getPaymentStatus())) return view(o); // idempotent webhook replay
            if ("CANCELLED".equals(o.getStatus())) { // money arrived for an order that was already cancelled: give it back
                o.setPaymentStatus("PAID"); orders.save(o);
                try { payment.post("/api/internal/payments/refund", Map.of("orderId", orderId, "amount", o.getTotal(), "reason", "Order was cancelled before payment completed"), Object.class); } catch (RuntimeException e) { log.error("Late payment refund failed for {}: {}", orderId, e.getMessage()); }
                return view(o);
            }
            tx.executeWithoutResult(st -> { Order x = orders.findById(orderId).orElseThrow(); String from = x.getStatus(); x.setPaymentStatus("PAID"); x.setStatus("CONFIRMED"); orders.save(x); hist(orderId, from, "CONFIRMED", "Payment received (" + paymentId + ")", "payment");
                outbox(orderId, "OrderPaid", "{\"orderId\":\"" + orderId + "\",\"paymentId\":\"" + paymentId + "\"}"); });
            try { inventory.post("/api/internal/inventory/confirm", Map.of("orderRef", o.getOrderNumber()), Object.class); } catch (RuntimeException e) { log.error("Stock confirm failed for {}: {}", o.getOrderNumber(), e.getMessage()); }
        } else if ("FAILED".equals(status) && "PENDING_PAYMENT".equals(o.getStatus())) {
            o.setPaymentStatus("FAILED"); orders.save(o); hist(orderId, o.getStatus(), o.getStatus(), "Payment attempt failed; the customer can retry", "payment");
            outbox(orderId, "PaymentFailed", "{\"orderId\":\"" + orderId + "\"}");
        }
        return view(orders.findById(orderId).orElseThrow());
    }

    /** Back to PENDING after the customer starts another payment attempt. */
    public void paymentRetrying(UUID orderId) { orders.findById(orderId).ifPresent(o -> { if ("FAILED".equals(o.getPaymentStatus()) && "PENDING_PAYMENT".equals(o.getStatus())) { o.setPaymentStatus("PENDING"); orders.save(o); } }); }

    // ---- cancel ----
    public OrderView cancel(AuthUser u, UUID id, String reason) {
        require(u, "VIEW_OWN_ORDERS", Map.of());
        Order o = orders.findByIdAndUserId(id, u.userId()).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));
        return doCancel(o, reason, "customer");
    }

    OrderView doCancel(Order o, String reason, String actor) {
        if (!List.of("PENDING_PAYMENT", "CONFIRMED").contains(o.getStatus())) throw ApiException.conflict("NOT_CANCELLABLE", "An order that is " + o.getStatus().toLowerCase().replace('_', ' ') + " can no longer be cancelled");
        List<Fulfilment> fs = fulfilments.findByOrderId(o.getId());
        if (fs.stream().anyMatch(f -> !List.of("PENDING", "CANCELLED").contains(f.getStatus()))) throw ApiException.conflict("NOT_CANCELLABLE", "The seller has already started processing this order. Please request a return after delivery instead.");
        boolean paid = "PAID".equals(o.getPaymentStatus());
        tx.executeWithoutResult(st -> {
            Order x = orders.findById(o.getId()).orElseThrow(); String from = x.getStatus(); x.setStatus("CANCELLED"); x.setCancelReason(reason); if (paid) x.setPaymentStatus("REFUNDED"); orders.save(x);
            fulfilments.findByOrderId(x.getId()).forEach(f -> { f.setStatus("CANCELLED"); fulfilments.save(f); });
            hist(x.getId(), from, "CANCELLED", reason, actor); outbox(x.getId(), "OrderCancelled", "{\"orderId\":\"" + x.getId() + "\",\"orderNumber\":\"" + x.getOrderNumber() + "\"}");
        });
        try { inventory.post("/api/internal/inventory/release", Map.of("orderRef", o.getOrderNumber()), Object.class); } catch (RuntimeException e) { log.error("Stock release failed for {}: {}", o.getOrderNumber(), e.getMessage()); }
        if (o.getCouponCode() != null) try { pricing.post("/api/internal/pricing/reverse", Map.of("orderRef", o.getOrderNumber()), Object.class); } catch (RuntimeException e) { log.error("Coupon reversal failed for {}: {}", o.getOrderNumber(), e.getMessage()); }
        if (paid) try { payment.post("/api/internal/payments/refund", Map.of("orderId", o.getId(), "amount", o.getTotal(), "reason", reason), Object.class); } catch (RuntimeException e) { log.error("Refund request failed for {}: {}", o.getOrderNumber(), e.getMessage()); }
        return view(orders.findById(o.getId()).orElseThrow());
    }

    @Scheduled(fixedDelay = 120_000)
    public void cancelUnpaid() {
        for (Order o : orders.findByStatusAndCreatedAtBefore("PENDING_PAYMENT", Instant.now().minus(props.unpaidOrderMinutes(), ChronoUnit.MINUTES))) {
            try { doCancel(o, "Payment was not completed in time", "system"); } catch (RuntimeException e) { log.warn("Unpaid order {} not cancelled: {}", o.getOrderNumber(), e.getMessage()); }
        }
    }

    // ---- customer queries ----
    public PageResult<Order> myOrders(AuthUser u, int page, int size) {
        require(u, "VIEW_OWN_ORDERS", Map.of());
        Page<Order> p = orders.findByUserIdOrderByCreatedAtDesc(u.userId(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50)));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }
    public OrderView myOrder(AuthUser u, UUID id) {
        require(u, "VIEW_OWN_ORDERS", Map.of());
        return view(orders.findByIdAndUserId(id, u.userId()).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found")));
    }

    // ---- seller ----
    String sellerId(AuthUser u) { require(u, "MANAGE_OWN_ORDERS", Map.of()); return seller.get("/api/internal/seller/by-user/" + u.userId(), SellerRef.class).sellerId().toString(); }

    SellerOrderView sv(Fulfilment f) {
        Order o = orders.findById(f.getOrderId()).orElseThrow();
        Set<UUID> ids = fItems.findByFulfilmentIdIn(List.of(f.getId())).stream().map(FulfilmentItem::getOrderItemId).collect(Collectors.toSet());
        return new SellerOrderView(f, o.getOrderNumber(), o.getStatus(), o.getPaymentStatus(), addresses.findByOrderId(o.getId()).orElse(null), items.findByOrderIdOrderBySkuAsc(o.getId()).stream().filter(i -> ids.contains(i.getId())).toList(), o.getCreatedAt());
    }

    /** Sellers only see orders that are actually confirmed (paid or cash-on-delivery) - never unpaid ones. */
    public PageResult<SellerOrderView> sellerOrders(AuthUser u, String status, int page, int size) {
        String sid = sellerId(u); PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50));
        Page<Fulfilment> p = status == null || status.isBlank() ? fulfilments.findBySellerIdOrderByCreatedAtDesc(sid, pr) : fulfilments.findBySellerIdAndStatusOrderByCreatedAtDesc(sid, status, pr);
        List<SellerOrderView> v = p.getContent().stream().map(this::sv).filter(x -> !"PENDING_PAYMENT".equals(x.orderStatus())).toList();
        return new PageResult<>(v, p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }
    public SellerOrderView sellerOrder(AuthUser u, UUID fid) { return sv(ownFulfilment(u, fid)); }
    public Map<String, Long> sellerStats(AuthUser u) { String sid = sellerId(u); Map<String, Long> m = new LinkedHashMap<>(); for (String s : List.of("PENDING", "PROCESSING", "PACKED", "SHIPPED", "DELIVERED", "CANCELLED")) m.put(s.toLowerCase(), fulfilments.countBySellerIdAndStatus(sid, s)); return m; }

    Fulfilment ownFulfilment(AuthUser u, UUID fid) { String sid = sellerId(u); return fulfilments.findById(fid).filter(f -> f.getSellerId().equals(sid)).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found")); }

    public SellerOrderView sellerAdvance(AuthUser u, UUID fid, String target) {
        Fulfilment f = ownFulfilment(u, fid);
        Order o = orders.findById(f.getOrderId()).orElseThrow();
        if (!List.of("CONFIRMED", "PROCESSING").contains(o.getStatus())) throw ApiException.conflict("ORDER_NOT_ACTIVE", "This order is " + o.getStatus().toLowerCase().replace('_', ' '));
        int from = SELLER_STEPS.indexOf(f.getStatus()), to = SELLER_STEPS.indexOf(target);
        if (to != from + 1 || to > 2) throw ApiException.conflict("INVALID_TRANSITION", "A " + f.getStatus().toLowerCase() + " order can't move to " + target.toLowerCase());
        setFulfilment(f, target, "Seller marked the order " + target.toLowerCase(), "seller");
        return sv(fulfilments.findById(fid).orElseThrow());
    }

    /** Called by shipping-service once a shipment is created/delivered. */
    public SellerOrderView internalFulfilment(UUID fid, String target) {
        Fulfilment f = fulfilments.findById(fid).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Fulfilment not found"));
        int from = SELLER_STEPS.indexOf(f.getStatus()), to = SELLER_STEPS.indexOf(target);
        if (to < 0 || to <= from) { return sv(f); } // replay
        if (!List.of("SHIPPED", "DELIVERED").contains(target)) throw ApiException.badRequest("INVALID_TARGET", "Only SHIPPED or DELIVERED can be set here");
        if ("SHIPPED".equals(target)) { Order o = orders.findById(f.getOrderId()).orElseThrow(); try { inventory.post("/api/internal/inventory/commit", Map.of("orderRef", o.getOrderNumber()), Object.class); } catch (RuntimeException e) { log.error("Stock commit failed for {}: {}", o.getOrderNumber(), e.getMessage()); } }
        setFulfilment(f, target, "Shipment " + target.toLowerCase(), "shipping");
        if ("DELIVERED".equals(target)) collectCod(f.getOrderId());
        return sv(fulfilments.findById(fid).orElseThrow());
    }

    /** Cash on delivery: once everything is delivered the cash is considered collected and a payment record is created. */
    void collectCod(UUID orderId) {
        Order o = orders.findById(orderId).orElseThrow();
        if (!"COD".equals(o.getPaymentMethod()) || !"DELIVERED".equals(o.getStatus()) || !"COD_DUE".equals(o.getPaymentStatus())) return;
        try { payment.post("/api/internal/payments/cod-collected", Map.of("orderId", o.getId(), "userId", o.getUserId(), "amount", o.getTotal()), Object.class); }
        catch (RuntimeException e) { log.error("COD payment record failed for {}: {}", o.getOrderNumber(), e.getMessage()); return; }
        o.setPaymentStatus("PAID"); orders.save(o); hist(o.getId(), o.getStatus(), o.getStatus(), "Cash collected on delivery", "shipping");
    }

    /** Called by returns-service when every unit of an order has been returned and refunded. */
    public void markReturned(UUID orderId) { Order o = orders.findById(orderId).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found")); if ("DELIVERED".equals(o.getStatus())) { o.setStatus("RETURNED"); o.setPaymentStatus("REFUNDED"); orders.save(o); hist(orderId, "DELIVERED", "RETURNED", "All items returned and refunded", "returns"); } }

    void setFulfilment(Fulfilment f, String target, String reason, String actor) {
        tx.executeWithoutResult(st -> {
            Fulfilment x = fulfilments.findById(f.getId()).orElseThrow(); x.setStatus(target); fulfilments.save(x);
            Order o = orders.findById(x.getOrderId()).orElseThrow(); String derived = derive(fulfilments.findByOrderId(o.getId()));
            if (!derived.equals(o.getStatus())) { String from = o.getStatus(); o.setStatus(derived); orders.save(o); hist(o.getId(), from, derived, reason, actor); outbox(o.getId(), "Order" + derived.charAt(0) + derived.substring(1).toLowerCase(), "{\"orderId\":\"" + o.getId() + "\"}"); }
            else hist(o.getId(), o.getStatus(), o.getStatus(), reason, actor);
        });
    }

    static String derive(List<Fulfilment> fs) {
        List<String> live = fs.stream().map(Fulfilment::getStatus).filter(s -> !s.equals("CANCELLED")).toList();
        if (live.isEmpty()) return "CANCELLED";
        if (live.stream().allMatch(s -> s.equals("DELIVERED"))) return "DELIVERED";
        if (live.stream().allMatch(s -> s.equals("SHIPPED") || s.equals("DELIVERED"))) return "SHIPPED";
        if (live.stream().anyMatch(s -> !s.equals("PENDING"))) return "PROCESSING";
        return "CONFIRMED";
    }

    // ---- admin ----
    public PageResult<Order> adminList(AuthUser u, String status, String q, int page, int size) {
        require(u, "VIEW_ORDERS", Map.of("request.method", "GET"));
        Page<Order> p = orders.search(status == null ? "" : status, q == null ? "" : q.trim(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), Sort.by("createdAt").descending()));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }
    public OrderView adminOrder(AuthUser u, UUID id) { require(u, "VIEW_ORDERS", Map.of("request.method", "GET")); return view(orders.findById(id).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"))); }

    public Map<String, Object> analytics(AuthUser u) {
        require(u, "VIEW_ORDERS", Map.of("request.method", "GET"));
        Map<String, Object> m = new LinkedHashMap<>(); Map<String, Long> by = new LinkedHashMap<>();
        for (String s : List.of("PENDING_PAYMENT", "CONFIRMED", "PROCESSING", "SHIPPED", "DELIVERED", "CANCELLED", "RETURNED")) by.put(s.toLowerCase(), orders.countByStatus(s));
        m.put("byStatus", by); m.put("revenue", money(orders.revenue())); m.put("orders", orders.count());
        List<Map<String, Object>> daily = new ArrayList<>();
        for (Object[] r : orders.daily(Instant.now().minus(30, ChronoUnit.DAYS))) { Map<String, Object> d = new LinkedHashMap<>(); d.put("date", String.valueOf(r[0])); d.put("orders", ((Number) r[1]).longValue()); d.put("revenue", money(new BigDecimal(String.valueOf(r[2])))); daily.add(d); }
        m.put("daily", daily); return m;
    }

    // ---- internal ----
    /** Reviews may only be written by people who really received the product. */
    public boolean verifiedPurchase(UUID userId, String productId) { return items.deliveredCount(userId, productId) > 0; }

    /** Delivered goods in a period, for seller settlement. Net line value (after discounts, incl. GST) is what commission is charged on. */
    public List<Map<String, Object>> deliveredItems(Instant from, Instant to) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Fulfilment f : fulfilments.findByStatusAndUpdatedAtGreaterThanEqualAndUpdatedAtLessThan("DELIVERED", from, to)) {
            Order o = orders.findById(f.getOrderId()).orElse(null); if (o == null) continue;
            Set<UUID> ids = fItems.findByFulfilmentIdIn(List.of(f.getId())).stream().map(FulfilmentItem::getOrderItemId).collect(Collectors.toSet());
            for (Item i : items.findByOrderIdOrderBySkuAsc(o.getId())) if (ids.contains(i.getId())) {
                Map<String, Object> m = new LinkedHashMap<>(); m.put("orderId", o.getId()); m.put("orderNumber", o.getOrderNumber()); m.put("orderItemId", i.getId()); m.put("sellerId", f.getSellerId()); m.put("sku", i.getSku()); m.put("quantity", i.getQuantity()); m.put("lineTotal", i.getLineTotal()); m.put("deliveredAt", f.getUpdatedAt()); out.add(m);
            }
        }
        return out;
    }

    public SellerOrderView internalFulfilmentView(UUID fid) { return sv(fulfilments.findById(fid).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Fulfilment not found"))); }
    public OrderView internalOrder(UUID id) { return view(orders.findById(id).orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"))); }
}
