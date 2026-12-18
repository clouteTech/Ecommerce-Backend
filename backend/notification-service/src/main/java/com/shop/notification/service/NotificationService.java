package com.shop.notification.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventConsumerRunner;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.notification.config.AppProps;
import com.shop.notification.domain.Entities.*;
import com.shop.notification.domain.repo.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns domain events from Kafka into in-app notifications and emails (Mailpit locally).
 * Idempotent: processed_events.event_id plus a per-recipient dedupe key mean a replayed event never notifies twice.
 */
@Service
public class NotificationService {
    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final Pattern VAR = Pattern.compile("\\{\\{(\\w+)}}");
    private final TemplateRepository templates; private final NotificationRepository notifications; private final JavaMailSender mail; private final AppProps props; private final ObjectMapper json; private final JdbcTemplate jdbc;
    private final InternalClient authz, identity, customer, seller, orders; private final String bootstrap; private EventConsumerRunner consumer;

    public NotificationService(TemplateRepository templates, NotificationRepository notifications, JavaMailSender mail, AppProps props, ObjectMapper json, JdbcTemplate jdbc, @Qualifier("authzClient") InternalClient authz,
                               @Qualifier("identityClient") InternalClient identity, @Qualifier("customerClient") InternalClient customer, @Qualifier("sellerClient") InternalClient seller, @Qualifier("orderClient") InternalClient orders,
                               @Value("${KAFKA_BOOTSTRAP:}") String bootstrap) {
        this.templates = templates; this.notifications = notifications; this.mail = mail; this.props = props; this.json = json; this.jdbc = jdbc; this.authz = authz; this.identity = identity; this.customer = customer; this.seller = seller; this.orders = orders; this.bootstrap = bootstrap;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    record UserInfo(UUID userId, String email, String username, String userType, String status) {}
    record SellerInfo(UUID sellerId, String businessName, UUID userId) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}

    @PostConstruct void start() { consumer = new EventConsumerRunner(bootstrap, "notification-service", json, this::handle).start(); }
    @PreDestroy void stop() { if (consumer != null) consumer.close(); }

    // ---- event routing ----
    enum Who { CUSTOMER, SELLERS, SELLER, ADMINS }
    record Rule(Who who, String template, boolean email, boolean customerOptOutApplies, String link) {}

    List<Rule> rulesFor(EventEnvelope e) {
        JsonNode d = e.data(); String status = d.path("status").asText("");
        return switch (e.type()) {
            case "OrderCreated" -> "CONFIRMED".equals(status) ? List.of(new Rule(Who.CUSTOMER, "ORDER_PLACED", true, true, "/orders/" + d.path("orderId").asText()), new Rule(Who.SELLERS, "NEW_ORDER", true, false, "/seller/orders")) : List.of();
            case "OrderPaid" -> List.of(new Rule(Who.CUSTOMER, "ORDER_PAID", true, true, "/orders/" + d.path("orderId").asText()), new Rule(Who.SELLERS, "NEW_ORDER", true, false, "/seller/orders"));
            case "PaymentFailed" -> List.of(new Rule(Who.CUSTOMER, "PAYMENT_FAILED", true, true, "/orders/" + d.path("orderId").asText()));
            case "OrderCancelled" -> List.of(new Rule(Who.CUSTOMER, "ORDER_CANCELLED", true, true, "/orders/" + d.path("orderId").asText()), new Rule(Who.SELLERS, "ORDER_CANCELLED_SELLER", false, false, "/seller/orders"));
            case "OrderProcessing", "OrderShipped", "OrderDelivered" -> List.of(new Rule(Who.CUSTOMER, "ORDER_STATUS", false, true, "/orders/" + d.path("orderId").asText()));
            case "ShipmentCreated" -> List.of(new Rule(Who.CUSTOMER, "SHIPMENT_CREATED", true, true, "/orders/" + d.path("orderId").asText()));
            case "ShipmentDelivered" -> List.of(new Rule(Who.CUSTOMER, "SHIPMENT_DELIVERED", true, true, "/orders/" + d.path("orderId").asText()));
            case "ReturnRequested" -> List.of(new Rule(Who.CUSTOMER, "RETURN_ACK", true, true, "/returns/" + d.path("returnId").asText()), new Rule(Who.SELLER, "RETURN_REQUESTED_SELLER", true, false, "/seller/returns/" + d.path("returnId").asText()));
            case "ReturnApproved", "ReturnRejected", "ReturnReceived", "ReturnClosed", "ReturnCancelled" -> List.of(new Rule(Who.CUSTOMER, "RETURN_UPDATE", e.type().equals("ReturnApproved") || e.type().equals("ReturnRejected"), true, "/returns/" + d.path("returnId").asText()));
            case "RefundCompleted" -> d.has("userId") ? List.of(new Rule(Who.CUSTOMER, "REFUND_COMPLETED", true, true, "/returns/" + d.path("returnId").asText())) : List.of();
            case "RefundFailed" -> List.of(new Rule(Who.ADMINS, "REFUND_FAILED_ADMIN", false, false, "/admin/refunds"));
            case "SettlementApproved", "PayoutCompleted" -> List.of(new Rule(Who.SELLER, "SETTLEMENT_UPDATE", true, false, "/seller/earnings"));
            case "SellerStatusChanged" -> List.of(new Rule(Who.SELLER, "SELLER_STATUS", true, false, "/seller/kyc"));
            case "ProductSubmitted" -> List.of(new Rule(Who.ADMINS, "PRODUCT_SUBMITTED_ADMIN", false, false, "/admin/products"));
            case "ProductApproved", "ProductRejected", "ProductChangesRequested", "ProductPublished", "ProductUnpublished" -> List.of(new Rule(Who.SELLER, "PRODUCT_STATUS", false, false, "/seller/products/" + d.path("productId").asText()));
            case "LowStockDetected" -> List.of(new Rule(Who.SELLER, "LOW_STOCK", false, false, "/seller/inventory"));
            default -> List.of();
        };
    }

    @Transactional
    public void handle(EventEnvelope e) {
        if (jdbc.update("insert into processed_events (event_id, event_type) values (?, ?) on conflict do nothing", e.eventId(), e.type()) == 0) return; // already handled
        for (Rule r : rulesFor(e)) {
            Map<String, String> vars = vars(e);
            switch (r.who()) {
                case ADMINS -> deliver(e, r, null, "ADMINS", vars, null);
                case CUSTOMER -> { UUID uid = customerOf(e); if (uid != null) deliver(e, r, uid, "USER", vars, null); }
                case SELLER -> { UUID uid = sellerUser(e.data().path("sellerId").asText(null), e.data().path("userId").asText(null)); if (uid != null) deliver(e, r, uid, "USER", vars, null); }
                case SELLERS -> { for (JsonNode s : e.data().path("sellerIds")) { UUID uid = sellerUser(s.asText(), null); if (uid != null) deliver(e, r, uid, "USER", vars, null); } }
            }
        }
    }

    Map<String, String> vars(EventEnvelope e) {
        Map<String, String> m = new HashMap<>(); JsonNode d = e.data();
        d.fields().forEachRemaining(f -> { if (f.getValue().isValueNode()) m.put(f.getKey(), f.getValue().asText()); });
        m.putIfAbsent("orderNumber", ""); m.putIfAbsent("reason", ""); m.put("type", e.type());
        if (m.containsKey("status")) m.put("statusLabel", m.get("status").toLowerCase().replace('_', ' '));
        if (m.containsKey("total")) m.put("totalFormatted", "Rs. " + new java.math.BigDecimal(m.get("total")).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        if (m.containsKey("amount")) m.put("amountFormatted", "Rs. " + new java.math.BigDecimal(m.get("amount")).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        if (e.type().startsWith("Return")) m.put("returnStatus", e.type().substring(6).toLowerCase());
        return m;
    }

    UUID customerOf(EventEnvelope e) {
        String u = e.data().path("userId").asText(null);
        if (u != null && !u.isBlank()) return UUID.fromString(u);
        String order = e.data().path("orderId").asText(null); if (order == null) return null;
        try { return UUID.fromString(orders.get("/api/internal/orders/" + order, JsonNode.class).get("order").get("userId").asText()); } catch (RuntimeException ex) { throw ex; } // retried by the consumer
    }

    UUID sellerUser(String sellerId, String userIdIfKnown) {
        if (userIdIfKnown != null && !userIdIfKnown.isBlank() && !"null".equals(userIdIfKnown)) return UUID.fromString(userIdIfKnown);
        if (sellerId == null || sellerId.isBlank()) return null;
        return seller.get("/api/internal/seller/" + sellerId, SellerInfo.class).userId();
    }

    // ---- delivery ----
    void deliver(EventEnvelope e, Rule r, UUID userId, String audience, Map<String, String> vars, String ignored) {
        deliverChannel(e, r, userId, audience, vars, "IN_APP", null);
        if (r.email() && userId != null) {
            if (r.customerOptOutApplies()) { try { JsonNode p = customer.get("/api/internal/customer/" + userId + "/preferences", JsonNode.class); if (!p.path("orderUpdates").asBoolean(true)) return; } catch (RuntimeException ex) { /* no preference service: default is to notify */ } }
            String to; try { to = identity.get("/api/internal/identity/users/" + userId, UserInfo.class).email(); } catch (RuntimeException ex) { log.warn("No email for {}: {}", userId, ex.getMessage()); return; }
            deliverChannel(e, r, userId, audience, vars, "EMAIL", to);
        }
    }

    void deliverChannel(EventEnvelope e, Rule r, UUID userId, String audience, Map<String, String> vars, String channel, String emailTo) {
        Template t = templates.findByCodeAndChannelAndStatus(r.template(), channel, "ACTIVE").or(() -> "EMAIL".equals(channel) ? templates.findByCodeAndChannelAndStatus(r.template(), "IN_APP", "ACTIVE") : Optional.empty()).orElse(null);
        if (t == null) return;
        String key = e.eventId() + "|" + (userId == null ? audience : userId) + "|" + channel + "|" + r.template();
        if (notifications.existsByDedupeKey(key)) return;
        Notification n = new Notification(); n.setId(UUID.randomUUID()); n.setUserId(userId); n.setAudience(audience); n.setChannel(channel); n.setTemplateCode(r.template()); n.setTitle(fill(t.getSubject(), vars, false)); n.setBody(fill(t.getBody(), vars, false)); n.setLink(r.link()); n.setDedupeKey(key); n.setEmailTo(emailTo);
        if ("IN_APP".equals(channel)) n.setStatus("UNREAD");
        else {
            try {
                SimpleMailMessage m = new SimpleMailMessage(); m.setFrom(props.mailFrom()); m.setTo(emailTo); m.setSubject(n.getTitle()); m.setText(n.getBody() + (r.link() == null ? "" : "\n\nOpen: " + props.appBaseUrl() + r.link()) + "\n\n- MarketHub");
                mail.send(m); n.setStatus("SENT");
            } catch (RuntimeException ex) { n.setStatus("FAILED"); n.setError(ex.getMessage() == null ? "mail error" : (ex.getMessage().length() > 300 ? ex.getMessage().substring(0, 300) : ex.getMessage())); log.warn("Email to {} failed: {}", emailTo, ex.getMessage()); }
        }
        notifications.save(n);
    }

    /** {{name}} placeholders; values from events are plain text (the UI escapes on display), so nothing is HTML-injected. */
    static String fill(String tpl, Map<String, String> vars, boolean escape) {
        Matcher m = VAR.matcher(tpl); StringBuilder sb = new StringBuilder();
        while (m.find()) { String v = vars.getOrDefault(m.group(1), ""); m.appendReplacement(sb, Matcher.quoteReplacement(escape ? HtmlUtils.htmlEscape(v) : v)); }
        m.appendTail(sb); return sb.toString().replaceAll(" {2,}", " ").trim();
    }

    // ---- inbox (every signed-in user) ----
    boolean isAdmin(AuthUser u) { return "ADMIN".equals(u.userType()) || "SUPER_ADMIN".equals(u.userType()); }
    public PageResult<Notification> inbox(AuthUser u, boolean unread, int page, int size) {
        Page<Notification> p = notifications.inbox(u.userId(), isAdmin(u), unread, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50)));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }
    public long unread(AuthUser u) { return notifications.unread(u.userId(), isAdmin(u)); }

    @Transactional
    public void read(AuthUser u, UUID id) {
        Notification n = notifications.findById(id).filter(x -> "IN_APP".equals(x.getChannel()) && (u.userId().equals(x.getUserId()) || ("ADMINS".equals(x.getAudience()) && isAdmin(u)))).orElseThrow(() -> ApiException.notFound("NOTIFICATION_NOT_FOUND", "Notification not found"));
        if (n.getReadAt() == null) { n.setReadAt(java.time.Instant.now()); n.setStatus("READ"); notifications.save(n); }
    }
    @Transactional public int readAll(AuthUser u) { return notifications.readAll(u.userId(), isAdmin(u)); }

    // ---- admin ----
    void require(AuthUser u, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", Map.of("request.method", "GET")), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }
    public List<Template> templates(AuthUser u) { require(u, "MANAGE_PLATFORM_CONFIG"); return templates.findAllByOrderByCodeAscChannelAsc(); }
    public Template updateTemplate(AuthUser u, UUID id, String subject, String body, String status) {
        require(u, "MANAGE_PLATFORM_CONFIG");
        Template t = templates.findById(id).orElseThrow(() -> ApiException.notFound("TEMPLATE_NOT_FOUND", "Template not found"));
        Matcher m = VAR.matcher(subject + body); Set<String> allowed = Set.of("orderNumber", "totalFormatted", "amountFormatted", "statusLabel", "reason", "title", "sku", "available", "tracking", "returnStatus", "status", "type");
        while (m.find()) if (!allowed.contains(m.group(1))) throw ApiException.badRequest("UNKNOWN_PLACEHOLDER", "{{" + m.group(1) + "}} is not available. Allowed: " + new TreeSet<>(allowed));
        t.setSubject(subject.trim()); t.setBody(body.trim()); t.setStatus(status); return templates.save(t);
    }
    public PageResult<Notification> history(AuthUser u, String channel, String status, int page, int size) {
        require(u, "VIEW_AUDIT_LOGS");
        Page<Notification> p = notifications.history(channel == null ? "" : channel, status == null ? "" : status, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)));
        return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }
    public Map<String, Object> stats(AuthUser u) {
        require(u, "VIEW_AUDIT_LOGS"); Map<String, Object> m = new LinkedHashMap<>();
        m.put("emailsSent", notifications.countByChannelAndStatus("EMAIL", "SENT")); m.put("emailsFailed", notifications.countByChannelAndStatus("EMAIL", "FAILED")); m.put("inAppUnread", notifications.countByChannelAndStatus("IN_APP", "UNREAD")); m.put("inAppRead", notifications.countByChannelAndStatus("IN_APP", "READ")); return m;
    }
}
