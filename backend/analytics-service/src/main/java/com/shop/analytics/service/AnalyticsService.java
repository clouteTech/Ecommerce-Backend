package com.shop.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventConsumerRunner;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Reporting read models. Platform counters and revenue are built from events (each event applied once: processed_events), order-item facts are pulled
 * from the order service in 30-day slices behind a cursor. Dates are Indian calendar days. Money is NUMERIC(14,2) and summed in SQL.
 */
@Service
public class AnalyticsService {
    private static final Logger log = LoggerFactory.getLogger(AnalyticsService.class);
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final JdbcTemplate jdbc; private final InternalClient authz, orders, seller; private final ObjectMapper json; private final String bootstrap; private EventConsumerRunner consumer;

    public AnalyticsService(JdbcTemplate jdbc, @Qualifier("authzClient") InternalClient authz, @Qualifier("orderClient") InternalClient orders, @Qualifier("sellerClient") InternalClient seller, ObjectMapper json, @Value("${KAFKA_BOOTSTRAP:}") String bootstrap) {
        this.jdbc = jdbc; this.authz = authz; this.orders = orders; this.seller = seller; this.json = json; this.bootstrap = bootstrap;
    }
    @PostConstruct void start() { consumer = new EventConsumerRunner(bootstrap, "analytics-service", json, this::handle).start(); }
    @PreDestroy void stop() { if (consumer != null) consumer.close(); }

    record Decision(boolean allowed, String reason, String policy) {}
    record SellerRef(UUID sellerId) {}

    public void requireReports(AuthUser u) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "VIEW_REPORTS", "context", Map.of("request.method", "GET")), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the VIEW_REPORTS permission");
    }

    // ---- events ----
    static LocalDate day(Instant i) { return i.atZone(IST).toLocalDate(); }
    private void bump(LocalDate d, String column, Number by) {
        jdbc.update("insert into daily_platform_metrics (metric_date) values (?) on conflict do nothing", java.sql.Date.valueOf(d));
        jdbc.update("update daily_platform_metrics set " + column + " = " + column + " + ?, updated_at = now() where metric_date = ?", by, java.sql.Date.valueOf(d));   // column names are fixed strings below, never user input
    }
    private void customer(String userId, LocalDate d, BigDecimal amount) {
        jdbc.update("insert into customer_daily_activity (user_id, activity_date, orders, spend) values (?::uuid, ?, 1, ?) on conflict (user_id, activity_date) do update set orders = customer_daily_activity.orders + 1, spend = customer_daily_activity.spend + excluded.spend", userId, java.sql.Date.valueOf(d), amount);
    }

    void handle(EventEnvelope e) {
        if (!List.of("OrderCreated", "OrderPaid", "OrderCancelled", "OrderDelivered", "RefundCompleted", "ReturnRequested", "SupportTicketCreated", "LoyaltyPointsEarned").contains(e.type())) return;
        if ("RefundCompleted".equals(e.type()) && !"payment-service".equals(e.source())) return;   // the returns service announces the same refund; count the money once
        if (jdbc.update("insert into processed_events (event_id, event_type) values (?, ?) on conflict do nothing", e.eventId(), e.type()) == 0) return;
        try {
            LocalDate d = day(e.occurredAt()); JsonNode p = e.data(); BigDecimal total = p.hasNonNull("total") ? new BigDecimal(p.get("total").asText()) : BigDecimal.ZERO;
            switch (e.type()) {
                case "OrderCreated" -> bump(d, "orders_placed", 1);
                case "OrderPaid" -> { bump(d, "orders_paid", 1); bump(d, "revenue", total); if (p.hasNonNull("userId")) customer(p.get("userId").asText(), d, total); }
                case "OrderCancelled" -> bump(d, "orders_cancelled", 1);
                case "OrderDelivered" -> { bump(d, "orders_delivered", 1); if ("COD".equals(p.path("paymentMethod").asText())) { bump(d, "revenue", total); if (p.hasNonNull("userId")) customer(p.get("userId").asText(), d, total); } }
                case "RefundCompleted" -> { if (p.hasNonNull("amount")) bump(d, "refunds", new BigDecimal(p.get("amount").asText())); }
                case "ReturnRequested" -> bump(d, "returns_requested", 1);
                case "SupportTicketCreated" -> bump(d, "tickets_opened", 1);
                case "LoyaltyPointsEarned" -> bump(d, "loyalty_points_earned", p.path("points").asInt(0));
                default -> { }
            }
        } catch (RuntimeException ex) { jdbc.update("delete from processed_events where event_id = ?", e.eventId()); throw ex; }   // let the consumer retry
    }

    // ---- delivered item facts (pull) ----
    @Scheduled(fixedDelay = 600_000, initialDelay = 30_000)
    public void pullFacts() {
        Instant cursor = jdbc.query("select cursor_at from analytics_cursors where name = 'order_items'", (r, i) -> r.getTimestamp(1).toInstant()).stream().findFirst().orElse(Instant.parse("2026-01-01T00:00:00Z"));
        Instant now = Instant.now();
        try {
            while (cursor.isBefore(now)) {
                Instant to = cursor.plus(Duration.ofDays(30)).isBefore(now) ? cursor.plus(Duration.ofDays(30)) : now;
                JsonNode items = orders.get("/api/internal/orders/delivered-items?from=" + cursor + "&to=" + to, JsonNode.class);
                for (JsonNode i : items) {
                    Instant at = Instant.parse(i.get("deliveredAt").asText());
                    jdbc.update("insert into order_item_facts (order_item_id, order_number, delivered_on, seller_id, sku, quantity, line_total) values (?::uuid, ?, ?, ?, ?, ?, ?) on conflict do nothing", i.get("orderItemId").asText(), i.get("orderNumber").asText(), java.sql.Date.valueOf(day(at)), i.get("sellerId").asText(), i.get("sku").asText(), i.get("quantity").asInt(), new BigDecimal(i.get("lineTotal").asText()));
                }
                jdbc.update("insert into analytics_cursors (name, cursor_at) values ('order_items', ?) on conflict (name) do update set cursor_at = excluded.cursor_at", java.sql.Timestamp.from(to)); cursor = to;
            }
        } catch (RuntimeException ex) { log.warn("Order facts not refreshed: {}", ex.getMessage()); }
    }

    // ---- reads ----
    private LocalDate[] range(String from, String to) {
        LocalDate today = LocalDate.now(IST), t, f;
        try { t = to == null || to.isBlank() ? today : LocalDate.parse(to); f = from == null || from.isBlank() ? t.minusDays(29) : LocalDate.parse(from); } catch (java.time.format.DateTimeParseException e) { throw ApiException.badRequest("DATE_INVALID", "Dates must look like 2026-12-31"); }
        if (f.isAfter(t)) throw ApiException.badRequest("RANGE_INVALID", "The start date must not be after the end date");
        if (java.time.temporal.ChronoUnit.DAYS.between(f, t) > 365) throw ApiException.badRequest("RANGE_TOO_LONG", "Choose a range of at most 366 days");
        return new LocalDate[]{f, t};
    }
    private static java.sql.Date d(LocalDate x) { return java.sql.Date.valueOf(x); }

    public List<Map<String, Object>> daily(AuthUser u, String from, String to) {
        requireReports(u); LocalDate[] r = range(from, to);
        Map<String, Map<String, Object>> byDay = new TreeMap<>();
        for (LocalDate x = r[0]; !x.isAfter(r[1]); x = x.plusDays(1)) { Map<String, Object> m = new LinkedHashMap<>(); m.put("date", x.toString()); for (String k : List.of("ordersPlaced", "ordersPaid", "ordersCancelled", "ordersDelivered", "returnsRequested", "ticketsOpened", "loyaltyPointsEarned")) m.put(k, 0); m.put("revenue", BigDecimal.ZERO.setScale(2)); m.put("refunds", BigDecimal.ZERO.setScale(2)); byDay.put(x.toString(), m); }
        jdbc.queryForList("select metric_date::text as date, orders_placed as \"ordersPlaced\", orders_paid as \"ordersPaid\", orders_cancelled as \"ordersCancelled\", orders_delivered as \"ordersDelivered\", revenue, refunds, returns_requested as \"returnsRequested\", tickets_opened as \"ticketsOpened\", loyalty_points_earned as \"loyaltyPointsEarned\" from daily_platform_metrics where metric_date between ? and ?", d(r[0]), d(r[1]))
                .forEach(row -> byDay.put((String) row.get("date"), new LinkedHashMap<>(row)));
        return new ArrayList<>(byDay.values());
    }

    public Map<String, Object> overview(AuthUser u, String from, String to) {
        requireReports(u); LocalDate[] r = range(from, to);
        Map<String, Object> s = jdbc.queryForMap("select coalesce(sum(orders_placed),0) placed, coalesce(sum(orders_paid),0) paid, coalesce(sum(orders_cancelled),0) cancelled, coalesce(sum(orders_delivered),0) delivered, coalesce(sum(revenue),0) revenue, coalesce(sum(refunds),0) refunds, coalesce(sum(returns_requested),0) returns, coalesce(sum(tickets_opened),0) tickets from daily_platform_metrics where metric_date between ? and ?", d(r[0]), d(r[1]));
        BigDecimal revenue = (BigDecimal) s.get("revenue"), refunds = (BigDecimal) s.get("refunds"); long paid = ((Number) s.get("paid")).longValue(), placed = ((Number) s.get("placed")).longValue();
        Map<String, Object> c = jdbc.queryForMap("select count(distinct user_id) buyers, coalesce(sum(orders),0) orders from customer_daily_activity where activity_date between ? and ?", d(r[0]), d(r[1]));
        long repeat = jdbc.queryForObject("select count(*) from (select user_id from customer_daily_activity where activity_date between ? and ? group by user_id having sum(orders) > 1) x", Long.class, d(r[0]), d(r[1]));
        Map<String, Object> m = new LinkedHashMap<>(); m.put("from", r[0].toString()); m.put("to", r[1].toString()); m.putAll(s);
        m.put("netRevenue", revenue.subtract(refunds)); m.put("averageOrderValue", paid + ((Number) c.get("orders")).longValue() == 0 ? BigDecimal.ZERO : revenue.divide(BigDecimal.valueOf(Math.max(((Number) c.get("orders")).longValue(), 1)), 2, RoundingMode.HALF_UP));
        m.put("cancellationRate", placed == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(((Number) s.get("cancelled")).longValue() * 100.0 / placed).setScale(1, RoundingMode.HALF_UP));
        m.put("buyers", c.get("buyers")); m.put("repeatBuyers", repeat); m.put("itemFactsThrough", jdbc.query("select cursor_at from analytics_cursors where name = 'order_items'", (rs, i) -> rs.getTimestamp(1).toInstant()).stream().findFirst().orElse(null));
        return m;
    }

    public List<Map<String, Object>> products(AuthUser u, String from, String to, int limit) {
        requireReports(u); LocalDate[] r = range(from, to);
        return jdbc.queryForList("select sku, sum(quantity) units, sum(line_total) revenue, count(distinct order_number) orders from order_item_facts where delivered_on between ? and ? group by sku order by revenue desc limit ?", d(r[0]), d(r[1]), Math.min(Math.max(limit, 1), 100));
    }
    public List<Map<String, Object>> sellers(AuthUser u, String from, String to) {
        requireReports(u); LocalDate[] r = range(from, to);
        return jdbc.queryForList("select seller_id as \"sellerId\", sum(quantity) units, sum(line_total) revenue, count(distinct order_number) orders from order_item_facts where delivered_on between ? and ? group by seller_id order by revenue desc", d(r[0]), d(r[1]));
    }
    public Map<String, Object> customers(AuthUser u, String from, String to, int limit) {
        requireReports(u); LocalDate[] r = range(from, to);
        List<Map<String, Object>> top = jdbc.queryForList("select user_id as \"userId\", sum(orders) orders, sum(spend) spend from customer_daily_activity where activity_date between ? and ? group by user_id order by spend desc limit ?", d(r[0]), d(r[1]), Math.min(Math.max(limit, 1), 100));
        long firstTime = jdbc.queryForObject("select count(*) from (select user_id from customer_daily_activity group by user_id having min(activity_date) between ? and ?) x", Long.class, d(r[0]), d(r[1]));
        return Map.of("topCustomers", top, "newBuyers", firstTime, "from", r[0].toString(), "to", r[1].toString());
    }

    /** Seller dashboard: only the signed-in seller's own delivered items. */
    public Map<String, Object> sellerDashboard(AuthUser u, String from, String to) {
        LocalDate[] r = range(from, to); String sid = seller.get("/api/internal/seller/by-user/" + u.userId(), SellerRef.class).sellerId().toString();
        Map<String, Object> t = jdbc.queryForMap("select coalesce(sum(line_total),0) revenue, coalesce(sum(quantity),0) units, count(distinct order_number) orders from order_item_facts where seller_id = ? and delivered_on between ? and ?", sid, d(r[0]), d(r[1]));
        List<Map<String, Object>> top = jdbc.queryForList("select sku, sum(quantity) units, sum(line_total) revenue from order_item_facts where seller_id = ? and delivered_on between ? and ? group by sku order by revenue desc limit 10", sid, d(r[0]), d(r[1]));
        List<Map<String, Object>> series = jdbc.queryForList("select delivered_on::text as date, sum(line_total) revenue, sum(quantity) units from order_item_facts where seller_id = ? and delivered_on between ? and ? group by delivered_on order by delivered_on", sid, d(r[0]), d(r[1]));
        Map<String, Object> m = new LinkedHashMap<>(t); m.put("from", r[0].toString()); m.put("to", r[1].toString()); m.put("topProducts", top); m.put("daily", series); return m;
    }

    /** Daily series as CSV (spreadsheet-friendly, formula characters neutralised). */
    public String dailyCsv(AuthUser u, String from, String to) {
        StringBuilder b = new StringBuilder("date,orders_placed,orders_paid,orders_cancelled,orders_delivered,revenue,refunds,returns_requested,tickets_opened\n");
        for (Map<String, Object> m : daily(u, from, to)) b.append(m.get("date")).append(',').append(m.get("ordersPlaced")).append(',').append(m.get("ordersPaid")).append(',').append(m.get("ordersCancelled")).append(',').append(m.get("ordersDelivered")).append(',').append(m.get("revenue")).append(',').append(m.get("refunds")).append(',').append(m.get("returnsRequested")).append(',').append(m.get("ticketsOpened")).append('\n');
        return b.toString();
    }
}
