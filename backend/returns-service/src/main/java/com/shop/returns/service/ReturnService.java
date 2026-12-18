package com.shop.returns.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.returns.config.AppProps;
import com.shop.returns.domain.Entities.*;
import com.shop.returns.domain.repo.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ReturnService {
    private static final Logger log = LoggerFactory.getLogger(ReturnService.class);
    private final com.shop.common.client.ConfigLookup config; private final ReturnRepository returns; private final ItemRepository items; private final RefundRepository refunds; private final HistoryRepository history;
    private final InternalClient authz, orders, payment, inventory, seller; private final AppProps props; private final JdbcTemplate jdbc; private final TransactionTemplate tx;

    public ReturnService(ReturnRepository returns, ItemRepository items, RefundRepository refunds, HistoryRepository history, @Qualifier("authzClient") InternalClient authz, @Qualifier("orderClient") InternalClient orders,
                         @Qualifier("paymentClient") InternalClient payment, @Qualifier("inventoryClient") InternalClient inventory, @Qualifier("sellerClient") InternalClient seller, AppProps props, JdbcTemplate jdbc, TransactionTemplate tx, com.shop.common.client.ConfigLookup config) {
        this.config = config;
        this.returns = returns; this.items = items; this.refunds = refunds; this.history = history; this.authz = authz; this.orders = orders; this.payment = payment; this.inventory = inventory; this.seller = seller; this.props = props; this.jdbc = jdbc; this.tx = tx;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    record SellerRef(UUID sellerId) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}
    public record ReturnView(Ret ret, List<Item> items, List<History> history, Refund refund) {}
    public record ItemRequest(UUID orderItemId, int quantity) {}

    void require(AuthUser u, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }
    String sellerId(AuthUser u) { require(u, "MANAGE_OWN_ORDERS"); return seller.get("/api/internal/seller/by-user/" + u.userId(), SellerRef.class).sellerId().toString(); }
    void outbox(UUID id, String type, String payload) { jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, type, payload); }
    void hist(UUID rid, String from, String to, String note, String actor) { History h = new History(); h.setId(UUID.randomUUID()); h.setReturnId(rid); h.setFromStatus(from); h.setToStatus(to); h.setNote(note.length() > 300 ? note.substring(0, 300) : note); h.setActor(actor); history.save(h); }
    ReturnView view(Ret r) { return new ReturnView(r, items.findByReturnId(r.getId()), history.findByReturnIdOrderByCreatedAtAsc(r.getId()), refunds.findByReturnId(r.getId()).orElse(null)); }
    PageResult<Ret> pg(Page<Ret> p) { return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages()); }
    static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }

    // ---- eligibility + request ----
    /** One return request per seller. Only delivered items inside the return window, never more than were bought. */
    public List<ReturnView> request(AuthUser u, UUID orderId, List<ItemRequest> req, String reason, String comments) {
        require(u, "REQUEST_RETURN");
        JsonNode v = orders.get("/api/internal/orders/" + orderId, JsonNode.class); JsonNode o = v.get("order");
        if (!u.userId().toString().equals(o.get("userId").asText())) throw ApiException.notFound("ORDER_NOT_FOUND", "Order not found");
        Map<String, JsonNode> bySeller = new HashMap<>(); for (JsonNode f : v.get("fulfilments")) bySeller.put(f.get("fulfilment").get("sellerId").asText(), f.get("fulfilment"));
        Map<UUID, JsonNode> oi = new HashMap<>(); for (JsonNode i : v.get("items")) oi.put(UUID.fromString(i.get("id").asText()), i);
        Map<String, List<ItemRequest>> grouped = new LinkedHashMap<>(); Set<UUID> seen = new HashSet<>();
        for (ItemRequest r : req) {
            if (!seen.add(r.orderItemId())) throw ApiException.badRequest("DUPLICATE_ITEM", "An item appears twice in the request");
            JsonNode item = oi.get(r.orderItemId()); if (item == null) throw ApiException.badRequest("ITEM_NOT_IN_ORDER", "An item does not belong to this order");
            JsonNode f = bySeller.get(item.get("sellerId").asText());
            if (f == null || !"DELIVERED".equals(f.get("status").asText())) throw ApiException.conflict("NOT_DELIVERED", item.get("title").asText() + " has not been delivered yet");
            if (Instant.parse(f.get("updatedAt").asText()).plus(config.integer("returns.window_days", props.returnWindowDays()), ChronoUnit.DAYS).isBefore(Instant.now())) throw ApiException.conflict("WINDOW_CLOSED", "The " + config.integer("returns.window_days", props.returnWindowDays()) + "-day return window for " + item.get("title").asText() + " has closed");
            long open = items.committedQty(r.orderItemId()); int bought = item.get("quantity").asInt();
            if (r.quantity() < 1 || r.quantity() + open > bought) throw ApiException.conflict("QUANTITY_EXCEEDED", "You can return at most " + Math.max(bought - open, 0) + " of " + item.get("title").asText());
            grouped.computeIfAbsent(item.get("sellerId").asText(), k -> new ArrayList<>()).add(r);
        }
        List<ReturnView> out = new ArrayList<>();
        for (var e : grouped.entrySet()) {
            Ret r = new Ret(); r.setId(UUID.randomUUID()); r.setOrderId(orderId); r.setUserId(u.userId()); r.setSellerId(e.getKey()); r.setReason(reason); r.setComments(comments); r.setOrderNumber(o.get("orderNumber").asText());
            BigDecimal total = BigDecimal.ZERO; List<Item> its = new ArrayList<>();
            for (ItemRequest q : e.getValue()) {
                JsonNode i = oi.get(q.orderItemId()); Item it = new Item(); it.setId(UUID.randomUUID()); it.setReturnId(r.getId()); it.setOrderItemId(q.orderItemId()); it.setSku(i.get("sku").asText()); it.setQuantity(q.quantity()); it.setTitle(i.get("title").asText());
                it.setRefundAmount(money(new BigDecimal(i.get("lineTotal").asText()).multiply(BigDecimal.valueOf(q.quantity())).divide(BigDecimal.valueOf(i.get("quantity").asInt()), 6, RoundingMode.HALF_UP))); total = total.add(it.getRefundAmount()); its.add(it);
            }
            r.setRefundAmount(total);
            tx.executeWithoutResult(st -> { returns.saveAndFlush(r); items.saveAll(its); hist(r.getId(), null, "REQUESTED", "Return requested: " + reason, "customer"); outbox(r.getId(), "ReturnRequested", "{\"returnId\":\"" + r.getId() + "\",\"orderId\":\"" + orderId + "\",\"userId\":\"" + u.userId() + "\",\"sellerId\":\"" + r.getSellerId() + "\",\"orderNumber\":\"" + r.getOrderNumber() + "\"}"); });
            out.add(view(r));
        }
        return out;
    }

    // ---- customer ----
    public PageResult<Ret> mine(AuthUser u, int page, int size) { require(u, "REQUEST_RETURN"); return pg(returns.findByUserIdOrderByCreatedAtDesc(u.userId(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50)))); }
    public ReturnView myOne(AuthUser u, UUID id) { require(u, "REQUEST_RETURN"); return view(returns.findByIdAndUserId(id, u.userId()).orElseThrow(() -> ApiException.notFound("RETURN_NOT_FOUND", "Return not found"))); }
    public ReturnView cancel(AuthUser u, UUID id) {
        Ret r = returns.findByIdAndUserId(id, u.userId()).orElseThrow(() -> ApiException.notFound("RETURN_NOT_FOUND", "Return not found"));
        return move(r, Set.of("REQUESTED"), "CANCELLED", "Cancelled by the customer", "customer");
    }

    /** Which of an order's items can still be returned (drives the "Return items" button). */
    public List<Map<String, Object>> eligible(AuthUser u, UUID orderId) {
        require(u, "REQUEST_RETURN");
        JsonNode v = orders.get("/api/internal/orders/" + orderId, JsonNode.class);
        if (!u.userId().toString().equals(v.get("order").get("userId").asText())) throw ApiException.notFound("ORDER_NOT_FOUND", "Order not found");
        Map<String, JsonNode> bySeller = new HashMap<>(); for (JsonNode f : v.get("fulfilments")) bySeller.put(f.get("fulfilment").get("sellerId").asText(), f.get("fulfilment"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode i : v.get("items")) {
            JsonNode f = bySeller.get(i.get("sellerId").asText()); long open = items.committedQty(UUID.fromString(i.get("id").asText())); int left = (int) (i.get("quantity").asInt() - open);
            boolean delivered = f != null && "DELIVERED".equals(f.get("status").asText()); boolean inWindow = delivered && !Instant.parse(f.get("updatedAt").asText()).plus(config.integer("returns.window_days", props.returnWindowDays()), ChronoUnit.DAYS).isBefore(Instant.now());
            Map<String, Object> m = new LinkedHashMap<>(); m.put("orderItemId", i.get("id").asText()); m.put("title", i.get("title").asText()); m.put("sku", i.get("sku").asText()); m.put("quantity", i.get("quantity").asInt()); m.put("returnable", left);
            m.put("eligible", inWindow && left > 0); m.put("why", !delivered ? "Not delivered yet" : !inWindow ? "Return window closed" : left <= 0 ? "Already returned or requested" : ""); out.add(m);
        }
        return out;
    }

    // ---- seller / admin decisions ----
    Ret loadFor(AuthUser u, UUID id) {
        Ret r = returns.findById(id).orElseThrow(() -> ApiException.notFound("RETURN_NOT_FOUND", "Return not found"));
        if ("SELLER".equals(u.userType())) { if (!sellerId(u).equals(r.getSellerId())) throw ApiException.notFound("RETURN_NOT_FOUND", "Return not found"); }
        else require(u, "MANAGE_RETURNS");
        return r;
    }
    String actor(AuthUser u) { return u.userType().toLowerCase(); }

    ReturnView move(Ret r, Set<String> from, String to, String note, String actor) {
        if (!from.contains(r.getStatus())) throw ApiException.conflict("INVALID_TRANSITION", "A return that is " + r.getStatus().toLowerCase().replace('_', ' ') + " cannot move to " + to.toLowerCase().replace('_', ' '));
        tx.executeWithoutResult(st -> { Ret x = returns.findById(r.getId()).orElseThrow(); String old = x.getStatus(); x.setStatus(to); x.setDecisionNote(note); returns.save(x); hist(x.getId(), old, to, note, actor);
            outbox(x.getId(), "Return" + to.charAt(0) + to.substring(1).toLowerCase(), "{\"returnId\":\"" + x.getId() + "\",\"orderId\":\"" + x.getOrderId() + "\",\"userId\":\"" + x.getUserId() + "\",\"sellerId\":\"" + x.getSellerId() + "\",\"orderNumber\":\"" + x.getOrderNumber() + "\"}"); });
        return view(returns.findById(r.getId()).orElseThrow());
    }

    public ReturnView decide(AuthUser u, UUID id, boolean approve, String note) {
        Ret r = loadFor(u, id);
        if (!approve && (note == null || note.trim().length() < 3)) throw ApiException.badRequest("NOTE_REQUIRED", "Please explain why the return is rejected");
        return move(r, Set.of("REQUESTED"), approve ? "APPROVED" : "REJECTED", note == null || note.isBlank() ? (approve ? "Return approved" : "Return rejected") : note.trim(), actor(u));
    }

    public ReturnView received(AuthUser u, UUID id) {
        ReturnView v = move(loadFor(u, id), Set.of("APPROVED"), "RECEIVED", "Returned goods received", actor(u));
        // the open pickup ends when the goods arrive
        jdbc.update("insert into return_pickup_events (id, pickup_id, status, note, actor) select gen_random_uuid(), id, 'RECEIVED', 'Goods received by the seller', ? from return_pickups where return_id = ? and status in ('SCHEDULED','PICKED_UP')", actor(u), id);
        jdbc.update("update return_pickups set status = 'RECEIVED', updated_at = now() where return_id = ? and status in ('SCHEDULED','PICKED_UP')", id);
        return v;
    }

    /** Inspection: accepted returns are refunded immediately; rejected ones are closed with no refund. */
    public ReturnView inspect(AuthUser u, UUID id, boolean accept, boolean restock, String note) {
        Ret r = loadFor(u, id);
        if (!"RECEIVED".equals(r.getStatus())) throw ApiException.conflict("INVALID_TRANSITION", "Mark the goods as received before inspecting them");
        if (!accept) { if (note == null || note.trim().length() < 3) throw ApiException.badRequest("NOTE_REQUIRED", "Please describe why the goods failed inspection"); return move(r, Set.of("RECEIVED"), "CLOSED", "Inspection failed: " + note.trim(), actor(u)); }
        tx.executeWithoutResult(st -> {
            Ret x = returns.findById(id).orElseThrow(); x.setStatus("REFUND_PENDING"); x.setRestock(restock); x.setDecisionNote(note == null ? "Inspection passed" : note.trim()); returns.save(x); hist(id, "RECEIVED", "REFUND_PENDING", "Inspection passed" + (restock ? "; goods will be restocked" : ""), actor(u));
            Refund f = new Refund(); f.setId(UUID.randomUUID()); f.setReturnId(id); f.setOrderId(x.getOrderId()); f.setAmount(x.getRefundAmount()); refunds.save(f);
        });
        return executeRefund(id);
    }

    ReturnView executeRefund(UUID returnId) {
        Ret r = returns.findById(returnId).orElseThrow(); Refund f = refunds.findByReturnId(returnId).orElseThrow(() -> ApiException.conflict("NO_REFUND", "No refund is pending for this return"));
        if ("COMPLETED".equals(f.getStatus())) return view(r);
        f.setAttempts(f.getAttempts() + 1);
        try {
            JsonNode res = payment.post("/api/internal/payments/refund", Map.of("orderId", r.getOrderId(), "amount", f.getAmount(), "reason", "Return " + r.getOrderNumber(), "returnId", r.getId(), "refundRef", "RET-" + r.getId()), JsonNode.class);
            tx.executeWithoutResult(st -> { f.setStatus("COMPLETED"); f.setPaymentRef(res.path("refundRef").asText("RET-" + r.getId())); f.setProcessedAt(Instant.now()); f.setFailureReason(null); refunds.save(f);
                Ret x = returns.findById(returnId).orElseThrow(); x.setStatus("REFUNDED"); returns.save(x); hist(returnId, "REFUND_PENDING", "REFUNDED", "Refund of " + f.getAmount().toPlainString() + " completed", "system");
                outbox(returnId, "RefundCompleted", "{\"returnId\":\"" + returnId + "\",\"orderId\":\"" + x.getOrderId() + "\",\"userId\":\"" + x.getUserId() + "\",\"amount\":" + f.getAmount().toPlainString() + "}"); });
            afterRefund(returns.findById(returnId).orElseThrow());
        } catch (RuntimeException e) {
            f.setStatus("FAILED"); f.setFailureReason(e.getMessage() == null ? "Refund failed" : (e.getMessage().length() > 300 ? e.getMessage().substring(0, 300) : e.getMessage())); refunds.save(f);
            hist(returnId, r.getStatus(), r.getStatus(), "Refund attempt " + f.getAttempts() + " failed: " + f.getFailureReason(), "system");
            outbox(returnId, "RefundFailed", "{\"returnId\":\"" + returnId + "\",\"orderId\":\"" + r.getOrderId() + "\",\"orderNumber\":\"" + r.getOrderNumber() + "\"}");
        }
        return view(returns.findById(returnId).orElseThrow());
    }

    /** Restock goods that can be resold, and flag the order as RETURNED once every unit was returned. */
    void afterRefund(Ret r) {
        if (r.isRestock()) for (Item i : items.findByReturnId(r.getId())) try { inventory.post("/api/internal/inventory/restore", Map.of("sku", i.getSku(), "quantity", i.getQuantity(), "reference", "Return " + r.getOrderNumber()), Object.class); } catch (RuntimeException e) { log.error("Restock failed for {}: {}", i.getSku(), e.getMessage()); }
        try {
            JsonNode v = orders.get("/api/internal/orders/" + r.getOrderId(), JsonNode.class); long bought = 0; for (JsonNode i : v.get("items")) bought += i.get("quantity").asInt();
            long returned = 0; for (Ret x : returns.findByOrderId(r.getOrderId())) if ("REFUNDED".equals(x.getStatus())) for (Item i : items.findByReturnId(x.getId())) returned += i.getQuantity();
            if (returned >= bought) orders.post("/api/internal/orders/" + r.getOrderId() + "/mark-returned", null, Object.class);
        } catch (RuntimeException e) { log.warn("Order not flagged as returned: {}", e.getMessage()); }
    }

    // ---- lists ----
    public PageResult<Ret> sellerList(AuthUser u, int page, int size) { return pg(returns.findBySellerIdOrderByCreatedAtDesc(sellerId(u), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50)))); }
    public ReturnView sellerOne(AuthUser u, UUID id) { return view(loadFor(u, id)); }
    public PageResult<Ret> adminList(AuthUser u, String status, int page, int size) { require(u, "MANAGE_RETURNS"); return pg(returns.search(status == null ? "" : status, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), org.springframework.data.domain.Sort.by("createdAt").descending()))); }
    public ReturnView adminOne(AuthUser u, UUID id) { require(u, "MANAGE_RETURNS"); return view(returns.findById(id).orElseThrow(() -> ApiException.notFound("RETURN_NOT_FOUND", "Return not found"))); }
    public Map<String, Long> stats(AuthUser u) { require(u, "MANAGE_RETURNS"); Map<String, Long> m = new LinkedHashMap<>(); for (String s : List.of("REQUESTED", "APPROVED", "RECEIVED", "REFUND_PENDING", "REFUNDED", "REJECTED", "CLOSED")) m.put(s.toLowerCase(), returns.countByStatus(s)); m.put("refundsFailed", refunds.countByStatus("FAILED")); return m; }

    public PageResult<Refund> adminRefunds(AuthUser u, int page, int size) { require(u, "MANAGE_REFUNDS"); Page<Refund> p = refunds.findAllByOrderByCreatedAtDesc(PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100))); return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages()); }
    public ReturnView retryRefund(AuthUser u, UUID refundId) {
        require(u, "MANAGE_REFUNDS"); Refund f = refunds.findById(refundId).orElseThrow(() -> ApiException.notFound("REFUND_NOT_FOUND", "Refund not found"));
        if (!"FAILED".equals(f.getStatus())) throw ApiException.conflict("NOT_FAILED", "Only failed refunds can be retried"); return executeRefund(f.getReturnId());
    }

    // ---- internal (finance settlement): completed refunds with per-item amounts ----
    public List<Map<String, Object>> completedRefunds(Instant from, Instant to) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Refund f : refunds.findByStatusAndProcessedAtBetween("COMPLETED", from, to)) {
            Ret r = returns.findById(f.getReturnId()).orElseThrow();
            for (Item i : items.findByReturnId(r.getId())) { Map<String, Object> m = new LinkedHashMap<>(); m.put("refundId", f.getId()); m.put("returnId", r.getId()); m.put("orderId", r.getOrderId()); m.put("orderItemId", i.getOrderItemId()); m.put("sellerId", r.getSellerId()); m.put("amount", i.getRefundAmount()); m.put("processedAt", f.getProcessedAt()); out.add(m); }
        }
        return out;
    }
}
