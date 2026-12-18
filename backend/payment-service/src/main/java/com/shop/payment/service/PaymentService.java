package com.shop.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.payment.config.AppProps;
import com.shop.payment.domain.Entities.*;
import com.shop.payment.domain.repo.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/**
 * Payments. Only the built-in LOCAL_TEST provider exists: it simulates a gateway but money never moves.
 * Outcomes always arrive through the signed webhook path (the simulator signs its own event), so the code that runs in tests is the code a real provider would use.
 */
@Service
public class PaymentService {
    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private final PaymentRepository payments; private final TxnRepository txns; private final RefundRepository refunds; private final InternalClient authz, orders;
    private final AppProps props; private final ObjectMapper json; private final JdbcTemplate jdbc; private final TransactionTemplate tx;

    public PaymentService(PaymentRepository payments, TxnRepository txns, RefundRepository refunds, @Qualifier("authzClient") InternalClient authz, @Qualifier("orderClient") InternalClient orders, AppProps props, ObjectMapper json, JdbcTemplate jdbc, TransactionTemplate tx) {
        this.payments = payments; this.txns = txns; this.refunds = refunds; this.authz = authz; this.orders = orders; this.props = props; this.json = json; this.jdbc = jdbc; this.tx = tx;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}
    void require(AuthUser u, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }
    void outbox(UUID id, String type, String payload) { jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, type, payload); }

    // ---- initiate ----
    public record Initiated(UUID paymentId, UUID orderId, BigDecimal amount, String currency, String provider, int attempt, boolean simulator, String status) {}

    public Initiated initiate(AuthUser u, UUID orderId) {
        require(u, "PLACE_ORDER");
        JsonNode view = orders.get("/api/internal/orders/" + orderId, JsonNode.class); JsonNode o = view.get("order");
        if (!u.userId().toString().equals(o.get("userId").asText())) throw ApiException.notFound("ORDER_NOT_FOUND", "Order not found");
        if (!"ONLINE".equals(o.get("paymentMethod").asText())) throw ApiException.conflict("NOT_ONLINE", "This order is paid on delivery");
        if (!"PENDING_PAYMENT".equals(o.get("status").asText())) throw ApiException.conflict("NOT_PAYABLE", "This order is " + o.get("status").asText().toLowerCase().replace('_', ' ') + " and cannot be paid");
        List<Payment> prior = payments.findByOrderIdOrderByAttemptNoAsc(orderId);
        if (prior.stream().anyMatch(p -> "SUCCESS".equals(p.getStatus()))) throw ApiException.conflict("ALREADY_PAID", "This order has already been paid");
        Optional<Payment> open = prior.stream().filter(p -> "INITIATED".equals(p.getStatus())).findFirst();
        if (open.isPresent()) return init(open.get()); // idempotent: double clicks return the same attempt
        if (prior.size() >= props.maxAttempts()) throw ApiException.conflict("TOO_MANY_ATTEMPTS", "Too many payment attempts. Please place a new order.");
        if (!prior.isEmpty()) try { orders.post("/api/internal/orders/" + orderId + "/payment-retry", null, Object.class); } catch (RuntimeException e) { log.warn("Order not told about retry: {}", e.getMessage()); }
        Payment p = new Payment(); p.setId(UUID.randomUUID()); p.setOrderId(orderId); p.setUserId(u.userId()); p.setAmount(new BigDecimal(o.get("total").asText())); p.setProvider(props.provider()); p.setAttemptNo(prior.size() + 1);
        try { payments.saveAndFlush(p); } catch (DataIntegrityViolationException e) { throw ApiException.conflict("PAYMENT_CONFLICT", "A payment for this order is already being processed"); }
        return init(p);
    }

    Initiated init(Payment p) { return new Initiated(p.getId(), p.getOrderId(), p.getAmount(), p.getCurrency(), p.getProvider(), p.getAttemptNo(), "LOCAL_TEST".equals(p.getProvider()), p.getStatus()); }

    // ---- simulator ----
    public Initiated simulate(AuthUser u, UUID paymentId, String outcome) {
        Payment p = payments.findByIdAndUserId(paymentId, u.userId()).orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND", "Payment not found"));
        if (!"LOCAL_TEST".equals(p.getProvider())) throw ApiException.badRequest("NOT_SIMULATED", "Only simulator payments can be simulated");
        if (!"INITIATED".equals(p.getStatus())) throw ApiException.conflict("ALREADY_SETTLED", "This payment attempt is already " + p.getStatus().toLowerCase());
        String event;
        try { event = json.writeValueAsString(Map.of("eventId", "SIM-" + UUID.randomUUID(), "paymentId", paymentId.toString(), "status", "SUCCESS".equals(outcome) ? "SUCCESS" : "FAILED", "amount", p.getAmount(), "reason", "SUCCESS".equals(outcome) ? "" : "Card declined (simulated)")); }
        catch (Exception e) { throw new IllegalStateException(e); }
        webhook(event, sign(event));
        return init(payments.findById(paymentId).orElseThrow());
    }

    // ---- webhook (same entry point a real provider would call) ----
    public static String hmac(String secret, String body) {
        try { Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256")); return HexFormat.of().formatHex(m.doFinal(body.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    String sign(String body) { return hmac(props.webhookSecret(), body); }

    public Map<String, String> webhook(String rawBody, String signature) {
        if (signature == null || !MessageDigest.isEqual(sign(rawBody).getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8))) throw ApiException.unauthorized("BAD_SIGNATURE", "Invalid webhook signature");
        JsonNode ev; try { ev = json.readTree(rawBody); } catch (Exception e) { throw ApiException.badRequest("MALFORMED_EVENT", "Malformed event"); }
        String eventId = ev.path("eventId").asText(""), status = ev.path("status").asText(""); UUID paymentId;
        try { paymentId = UUID.fromString(ev.path("paymentId").asText()); } catch (Exception e) { throw ApiException.badRequest("MALFORMED_EVENT", "Malformed event"); }
        if (eventId.isBlank() || !List.of("SUCCESS", "FAILED").contains(status)) throw ApiException.badRequest("MALFORMED_EVENT", "Malformed event");
        Payment p = payments.findById(paymentId).orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND", "Payment not found"));
        BigDecimal amount = ev.has("amount") ? new BigDecimal(ev.get("amount").asText()) : p.getAmount();
        if ("SUCCESS".equals(status) && amount.compareTo(p.getAmount()) != 0) throw ApiException.badRequest("AMOUNT_MISMATCH", "Paid amount does not match the order amount");
        boolean fresh = txns.findByProviderTxnId(eventId).isEmpty();
        if (fresh) {
            try {
                tx.executeWithoutResult(st -> {
                    Payment x = payments.findById(paymentId).orElseThrow();
                    Txn t = new Txn(); t.setId(UUID.randomUUID()); t.setPaymentId(paymentId); t.setType("CHARGE"); t.setStatus(status); t.setProviderTxnId(eventId); t.setAmount(amount); t.setNote(ev.path("reason").asText(null)); txns.saveAndFlush(t);
                    if ("INITIATED".equals(x.getStatus())) { x.setStatus(status); x.setFailureReason("FAILED".equals(status) ? ev.path("reason").asText("Payment failed") : null); payments.save(x);
                        outbox(x.getId(), "SUCCESS".equals(status) ? "PaymentCompleted" : "PaymentFailed", "{\"paymentId\":\"" + x.getId() + "\",\"orderId\":\"" + x.getOrderId() + "\"}"); }
                });
            } catch (DataIntegrityViolationException e) { log.info("Duplicate webhook {} ignored", eventId); }
        }
        // always (re)notify the order: it is idempotent, and this repairs a previous failed notification when the provider retries
        Payment fin = payments.findById(paymentId).orElseThrow();
        if ("INITIATED".equals(fin.getStatus())) return Map.of("status", "IGNORED");
        orders.post("/api/internal/orders/" + fin.getOrderId() + "/payment-result", Map.of("status", fin.getStatus(), "paymentId", fin.getId().toString()), Object.class);
        return Map.of("status", fresh ? "PROCESSED" : "DUPLICATE");
    }

    // ---- refunds ----
    public record RefundView(Refund refund, UUID orderId) {}

    /** Idempotent per refundRef. A LOCAL_TEST refund completes immediately. */
    public Refund refund(UUID orderId, BigDecimal amount, String reason, UUID returnId, String refundRef) {
        Payment p = payments.findByOrderIdOrderByAttemptNoAsc(orderId).stream().filter(x -> List.of("SUCCESS", "PARTIALLY_REFUNDED", "REFUNDED").contains(x.getStatus())).findFirst().orElseThrow(() -> ApiException.conflict("NOT_PAID", "There is no completed payment to refund for this order"));
        String ref = refundRef == null || refundRef.isBlank() ? "ORDER-" + orderId : refundRef;
        Optional<Refund> ex = refunds.findByRefundRef(ref); if (ex.isPresent()) return ex.get();
        BigDecimal already = refunds.refundedFor(p.getId());
        if (already.add(amount).compareTo(p.getAmount()) > 0) throw ApiException.badRequest("REFUND_EXCEEDS_PAYMENT", "Refund would exceed the amount paid (paid " + p.getAmount().toPlainString() + ", already refunded " + already.toPlainString() + ")");
        Refund r = new Refund(); r.setId(UUID.randomUUID()); r.setPaymentId(p.getId()); r.setAmount(amount.setScale(2, java.math.RoundingMode.HALF_UP)); r.setReason(reason); r.setRefundRef(ref); r.setReturnId(returnId);
        try {
            tx.executeWithoutResult(st -> {
                r.setCreatedAt(refunds.saveAndFlush(r).getCreatedAt());   // the saved copy carries the timestamp; keep it on r so the next save does not null it
                r.setStatus("COMPLETED"); r.setProcessedAt(Instant.now()); refunds.save(r);
                Txn t = new Txn(); t.setId(UUID.randomUUID()); t.setPaymentId(p.getId()); t.setType("REFUND"); t.setStatus("SUCCESS"); t.setProviderTxnId("RFD-" + r.getId()); t.setAmount(r.getAmount()); t.setNote(reason.length() > 200 ? reason.substring(0, 200) : reason); txns.save(t);
                Payment x = payments.findById(p.getId()).orElseThrow(); x.setStatus(already.add(r.getAmount()).compareTo(x.getAmount()) == 0 ? "REFUNDED" : "PARTIALLY_REFUNDED"); payments.save(x);
                outbox(r.getId(), "RefundCompleted", "{\"refundId\":\"" + r.getId() + "\",\"orderId\":\"" + orderId + "\",\"amount\":" + r.getAmount().toPlainString() + "}");
            });
        } catch (DataIntegrityViolationException e) { return refunds.findByRefundRef(ref).orElseThrow(); }
        return r;
    }

    /** Cash on delivery: a SUCCESS payment is recorded when the cash is collected, so later refunds have something to refund against. Idempotent. */
    public Payment codCollected(UUID orderId, UUID userId, BigDecimal amount) {
        Optional<Payment> ex = payments.findByOrderIdOrderByAttemptNoAsc(orderId).stream().filter(p -> "COD".equals(p.getMethod())).findFirst(); if (ex.isPresent()) return ex.get();
        Payment p = new Payment(); p.setId(UUID.randomUUID()); p.setOrderId(orderId); p.setUserId(userId); p.setAmount(amount); p.setMethod("COD"); p.setProvider("COD"); p.setStatus("SUCCESS");
        tx.executeWithoutResult(st -> { payments.saveAndFlush(p); Txn t = new Txn(); t.setId(UUID.randomUUID()); t.setPaymentId(p.getId()); t.setType("CHARGE"); t.setStatus("SUCCESS"); t.setProviderTxnId("COD-" + orderId); t.setAmount(amount); t.setNote("Cash collected on delivery"); txns.save(t);
            outbox(p.getId(), "PaymentCompleted", "{\"paymentId\":\"" + p.getId() + "\",\"orderId\":\"" + orderId + "\"}"); });
        return p;
    }

    // ---- queries ----
    public List<Payment> forOrder(AuthUser u, UUID orderId) { require(u, "PLACE_ORDER"); return payments.findByOrderIdOrderByAttemptNoAsc(orderId).stream().filter(p -> p.getUserId().equals(u.userId())).toList(); }

    public PageResult<Payment> adminList(AuthUser u, String status, int page, int size) {
        require(u, "VIEW_REPORTS");
        Page<Payment> p = payments.search(status == null ? "" : status, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), org.springframework.data.domain.Sort.by("createdAt").descending()));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    public Map<String, Object> adminDetail(AuthUser u, UUID id) {
        require(u, "VIEW_REPORTS");
        Payment p = payments.findById(id).orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND", "Payment not found"));
        return Map.of("payment", p, "transactions", txns.findByPaymentIdOrderByCreatedAtAsc(id), "refunds", refunds.findByPaymentIdOrderByCreatedAtAsc(id));
    }

    public PageResult<Refund> adminRefunds(AuthUser u, int page, int size) {
        require(u, "MANAGE_REFUNDS");
        Page<Refund> p = refunds.findAllByOrderByCreatedAtDesc(PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    public Map<String, Object> report(AuthUser u) {
        require(u, "VIEW_REPORTS");
        Map<String, Object> m = new LinkedHashMap<>(); Map<String, Long> by = new LinkedHashMap<>();
        for (String s : List.of("INITIATED", "SUCCESS", "FAILED", "PARTIALLY_REFUNDED", "REFUNDED")) by.put(s.toLowerCase(), payments.countByStatus(s));
        m.put("byStatus", by); m.put("collected", payments.collected()); m.put("refunded", refunds.totalRefunded()); m.put("provider", props.provider()); return m;
    }
}
