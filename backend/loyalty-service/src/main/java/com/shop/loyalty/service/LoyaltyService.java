package com.shop.loyalty.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.ConfigLookup;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Loyalty points. Delivered orders earn points that become usable only after the hold period (so a return cannot leave points behind);
 * points expire first-in-first-out; a refund takes back the points it earned; redeeming a reward issues a single-use coupon.
 * Every change is a row in loyalty_transactions with a unique (type, reference), so replayed events and repeated requests never double-count.
 */
@Service
public class LoyaltyService {
    private static final Logger log = LoggerFactory.getLogger(LoyaltyService.class);
    private static final SecureRandom RNG = new SecureRandom();
    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final ConfigLookup config; private final InternalClient authz, orders, pricing; private final ObjectMapper json; private final String bootstrap; private EventConsumerRunner consumer;

    public LoyaltyService(JdbcTemplate jdbc, TransactionTemplate tx, ConfigLookup config, @Qualifier("authzClient") InternalClient authz, @Qualifier("orderClient") InternalClient orders, @Qualifier("pricingClient") InternalClient pricing, ObjectMapper json, @Value("${KAFKA_BOOTSTRAP:}") String bootstrap) {
        this.jdbc = jdbc; this.tx = tx; this.config = config; this.authz = authz; this.orders = orders; this.pricing = pricing; this.json = json; this.bootstrap = bootstrap;
    }
    @PostConstruct void start() { consumer = new EventConsumerRunner(bootstrap, "loyalty-service", json, this::handle).start(); }
    @PreDestroy void stop() { if (consumer != null) consumer.close(); }

    record Decision(boolean allowed, String reason, String policy) {}
    public record Account(UUID id, UUID userId, int pointsBalance, int lifetimePoints, String status, String tier, int pendingPoints, int expiringSoon, Instant expiringSoonAt, String nextTier, Integer pointsToNextTier) {}
    public record Tx(UUID id, String type, int points, int remaining, String status, String reference, String orderNumber, Instant eligibleAt, Instant expiresAt, String note, Instant createdAt) {}
    public record Reward(UUID id, String name, String description, int pointsCost, String rewardType, BigDecimal value, int validDays, String status) {}
    public record Redemption(UUID id, String rewardName, int points, String couponCode, BigDecimal value, Instant validTo, int newBalance) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}

    public void require(AuthUser u, String permission, Map<String, Object> ctx) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", ctx), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }
    private void outbox(UUID id, String type, Map<String, Object> payload) {
        try { jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, type, json.writeValueAsString(payload)); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    // ---- rules (live configuration) ----
    int per100() { return Math.max(0, config.integer("loyalty.points_per_100", 5)); }
    int holdDays() { return Math.max(0, config.integer("loyalty.hold_days", 7)); }
    int expiryDays() { return Math.max(1, config.integer("loyalty.expiry_days", 365)); }
    String tier(int lifetime) { return lifetime >= config.integer("loyalty.gold_points", 5000) ? "GOLD" : lifetime >= config.integer("loyalty.silver_points", 1000) ? "SILVER" : "BRONZE"; }
    int pointsFor(BigDecimal amount) { return amount.multiply(BigDecimal.valueOf(per100())).divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN).intValue(); }

    /** The rules in force right now (no side effects). */
    public Map<String, Object> rules() { return Map.of("pointsPer100", per100(), "holdDays", holdDays(), "expiryDays", expiryDays(), "silverAt", config.integer("loyalty.silver_points", 1000), "goldAt", config.integer("loyalty.gold_points", 5000)); }

    // ---- accounts ----
    public UUID accountId(UUID userId) {
        List<UUID> a = jdbc.query("select id from loyalty_accounts where user_id = ?", (r, i) -> r.getObject(1, UUID.class), userId);
        if (!a.isEmpty()) return a.get(0);
        try { UUID id = UUID.randomUUID(); jdbc.update("insert into loyalty_accounts (id, user_id) values (?, ?)", id, userId); return id; }
        catch (DuplicateKeyException e) { return jdbc.queryForObject("select id from loyalty_accounts where user_id = ?", UUID.class, userId); }
    }

    public Account account(UUID userId) {
        UUID id = accountId(userId);
        Map<String, Object> a = jdbc.queryForMap("select points_balance, lifetime_points, status from loyalty_accounts where id = ?", id);
        int bal = (Integer) a.get("points_balance"), life = (Integer) a.get("lifetime_points");
        int pending = jdbc.queryForObject("select coalesce(sum(points),0) from loyalty_transactions where account_id = ? and type = 'EARN' and status = 'PENDING'", Integer.class, id);
        Map<String, Object> exp = jdbc.queryForList("select coalesce(sum(remaining),0) as pts, min(expires_at) as at from loyalty_transactions where account_id = ? and type = 'EARN' and status = 'POSTED' and remaining > 0 and expires_at <= now() + interval '30 days'", id).get(0);
        String tier = tier(life); int silver = config.integer("loyalty.silver_points", 1000), gold = config.integer("loyalty.gold_points", 5000);
        String next = "BRONZE".equals(tier) ? "SILVER" : "SILVER".equals(tier) ? "GOLD" : null; Integer toNext = next == null ? null : Math.max(0, ("SILVER".equals(next) ? silver : gold) - life);
        return new Account(id, userId, bal, life, (String) a.get("status"), tier, pending, ((Number) exp.get("pts")).intValue(), exp.get("at") == null ? null : ((java.sql.Timestamp) exp.get("at")).toInstant(), next, toNext);
    }

    private static final RowMapper<Tx> TX = (r, i) -> new Tx(r.getObject("id", UUID.class), r.getString("type"), r.getInt("points"), r.getInt("remaining"), r.getString("status"), r.getString("reference"), r.getString("order_number"),
            r.getTimestamp("eligible_at") == null ? null : r.getTimestamp("eligible_at").toInstant(), r.getTimestamp("expires_at") == null ? null : r.getTimestamp("expires_at").toInstant(), r.getString("note"), r.getTimestamp("created_at").toInstant());

    public PageResult<Tx> transactions(UUID userId, String type, int page, int size) {
        UUID id = accountId(userId); int sz = Math.min(Math.max(size, 1), 50), pg = Math.max(page, 0); String t = type == null || type.isBlank() ? null : type.toUpperCase();
        long total = jdbc.queryForObject("select count(*) from loyalty_transactions where account_id = ? and (?::text is null or type = ?)", Long.class, id, t, t);
        List<Tx> items = jdbc.query("select * from loyalty_transactions where account_id = ? and (?::text is null or type = ?) order by created_at desc limit ? offset ?", TX, id, t, t, sz, pg * sz);
        return new PageResult<>(items, pg, sz, total, (int) Math.ceil(total / (double) sz));
    }

    // ---- earning ----
    /** Creates the pending earn for a delivered order; usable after the hold period. Idempotent per order. */
    boolean recordEarn(UUID userId, String orderNumber, BigDecimal total, Instant deliveredAt) {
        int pts = pointsFor(total); if (pts <= 0) return false;
        UUID acc = accountId(userId);
        try {
            jdbc.update("insert into loyalty_transactions (account_id, type, points, remaining, status, reference, order_number, eligible_at, note) values (?, 'EARN', ?, 0, 'PENDING', ?, ?, ?, ?)",
                    acc, pts, "ORDER:" + orderNumber, orderNumber, java.sql.Timestamp.from(deliveredAt.plus(Duration.ofDays(holdDays()))), "Order " + orderNumber + " delivered");
            return true;
        } catch (DuplicateKeyException e) { return false; }
    }

    /** Moves matured pending earns to the balance. Runs every minute; safe to run twice (the row is claimed by an atomic update). */
    @Scheduled(fixedDelay = 60_000, initialDelay = 20_000)
    public void postMatured() {
        List<Map<String, Object>> due = jdbc.queryForList("select id, account_id, points from loyalty_transactions where type = 'EARN' and status = 'PENDING' and eligible_at <= now() order by eligible_at limit 200");
        for (Map<String, Object> d : due) {
            try {
                tx.executeWithoutResult(s -> {
                    int n = jdbc.update("update loyalty_transactions set status = 'POSTED', remaining = points, posted_at = now(), expires_at = now() + (? || ' days')::interval where id = ? and status = 'PENDING'", String.valueOf(expiryDays()), d.get("id"));
                    if (n == 1) {
                        jdbc.update("update loyalty_accounts set points_balance = points_balance + ?, lifetime_points = lifetime_points + ?, updated_at = now() where id = ?", d.get("points"), d.get("points"), d.get("account_id"));
                        UUID user = jdbc.queryForObject("select user_id from loyalty_accounts where id = ?", UUID.class, d.get("account_id"));
                        outbox((UUID) d.get("id"), "LoyaltyPointsEarned", new LinkedHashMap<>(Map.of("userId", user.toString(), "points", d.get("points"))));
                    }
                });
            } catch (RuntimeException e) { log.warn("Could not post loyalty earn {}: {}", d.get("id"), e.getMessage()); }
        }
    }

    /** Expires points past their date, oldest first. */
    @Scheduled(fixedDelay = 300_000, initialDelay = 40_000)
    public void expire() {
        List<Map<String, Object>> due = jdbc.queryForList("select id, account_id, remaining from loyalty_transactions where type = 'EARN' and status = 'POSTED' and remaining > 0 and expires_at <= now() order by expires_at limit 200");
        for (Map<String, Object> d : due) {
            try {
                tx.executeWithoutResult(s -> {
                    int rem = (Integer) d.get("remaining");
                    int n = jdbc.update("update loyalty_transactions set remaining = 0 where id = ? and remaining = ?", d.get("id"), rem);
                    if (n == 1) {
                        jdbc.update("insert into loyalty_transactions (account_id, type, points, status, reference, note, posted_at) values (?, 'EXPIRE', ?, 'POSTED', ?, 'Points expired', now())", d.get("account_id"), -rem, "EXPIRE:" + d.get("id"));
                        jdbc.update("update loyalty_accounts set points_balance = greatest(points_balance - ?, 0), updated_at = now() where id = ?", rem, d.get("account_id"));
                    }
                });
            } catch (RuntimeException e) { log.warn("Could not expire loyalty earn {}: {}", d.get("id"), e.getMessage()); }
        }
    }

    // ---- events ----
    void handle(EventEnvelope e) {
        if (!List.of("OrderDelivered", "RefundCompleted").contains(e.type())) return;
        // The payment service and the returns service both announce a completed refund; only the payment service's event is the money actually moving, so only it counts.
        if ("RefundCompleted".equals(e.type()) && !"payment-service".equals(e.source())) return;
        if (jdbc.update("insert into processed_events (event_id, event_type) values (?, ?) on conflict do nothing", e.eventId(), e.type()) == 0) return;   // replayed event
        try {
            JsonNode d = e.data();
            if ("OrderDelivered".equals(e.type())) {
                if (d.hasNonNull("userId") && d.hasNonNull("orderNumber") && d.hasNonNull("total")) recordEarn(UUID.fromString(d.get("userId").asText()), d.get("orderNumber").asText(), new BigDecimal(d.get("total").asText()), e.occurredAt());
            } else if (d.hasNonNull("orderId") && d.hasNonNull("amount")) {
                JsonNode o = orders.get("/api/internal/orders/" + d.get("orderId").asText(), JsonNode.class).get("order");
                reverseForRefund(UUID.fromString(o.get("userId").asText()), o.get("orderNumber").asText(), new BigDecimal(d.get("amount").asText()), d.hasNonNull("refundId") ? d.get("refundId").asText() : e.eventId().toString());
            }
        } catch (RuntimeException ex) { jdbc.update("delete from processed_events where event_id = ?", e.eventId()); throw ex; }   // let the consumer retry
    }

    /** A refund takes back the points it earned: from the pending earn if it has not matured, otherwise from the balance. */
    void reverseForRefund(UUID userId, String orderNumber, BigDecimal refunded, String refundRef) {
        int back = pointsFor(refunded); if (back <= 0) return; UUID acc = accountId(userId);
        List<Map<String, Object>> earn = jdbc.queryForList("select id, points, remaining, status from loyalty_transactions where account_id = ? and type = 'EARN' and reference = ?", acc, "ORDER:" + orderNumber);
        if (earn.isEmpty()) return;
        Map<String, Object> en = earn.get(0); int pts = (Integer) en.get("points");
        tx.executeWithoutResult(s -> {
            if ("PENDING".equals(en.get("status"))) {
                int left = Math.max(pts - back, 0);
                if (left == 0) jdbc.update("update loyalty_transactions set status = 'CANCELLED', note = 'Order refunded before the points were released' where id = ?", en.get("id"));
                else jdbc.update("update loyalty_transactions set points = ? where id = ?", left, en.get("id"));
            } else if ("POSTED".equals(en.get("status"))) {
                int take = Math.min(back, jdbc.queryForObject("select points_balance from loyalty_accounts where id = ?", Integer.class, acc)); if (take <= 0) return;
                try { jdbc.update("insert into loyalty_transactions (account_id, type, points, status, reference, order_number, note, posted_at) values (?, 'REVERSE', ?, 'POSTED', ?, ?, 'Points taken back after a refund', now())", acc, -take, "REFUND:" + refundRef, orderNumber); }
                catch (DuplicateKeyException dup) { return; }
                jdbc.update("update loyalty_accounts set points_balance = greatest(points_balance - ?, 0), updated_at = now() where id = ?", take, acc);
                jdbc.update("update loyalty_transactions set remaining = greatest(remaining - ?, 0) where id = ?", take, en.get("id"));
            }
        });
    }

    // ---- rewards ----
    private static final RowMapper<Reward> REWARD = (r, i) -> new Reward(r.getObject("id", UUID.class), r.getString("name"), r.getString("description"), r.getInt("points_cost"), r.getString("reward_type"), r.getBigDecimal("value"), r.getInt("valid_days"), r.getString("status"));
    public List<Reward> rewards(boolean activeOnly) { return jdbc.query("select * from loyalty_rewards " + (activeOnly ? "where status = 'ACTIVE' " : "") + "order by points_cost", REWARD); }

    public Reward createReward(AuthUser u, String name, String description, int cost, BigDecimal value, int validDays) {
        require(u, "MANAGE_PLATFORM_CONFIG", Map.of()); UUID id = UUID.randomUUID();
        jdbc.update("insert into loyalty_rewards (id, name, description, points_cost, value, valid_days, created_by) values (?,?,?,?,?,?,?)", id, name.trim(), description, cost, value.setScale(2, RoundingMode.HALF_UP), validDays, u.userId().toString());
        return jdbc.queryForObject("select * from loyalty_rewards where id = ?", REWARD, id);
    }
    public Reward setRewardStatus(AuthUser u, UUID id, String status) {
        require(u, "MANAGE_PLATFORM_CONFIG", Map.of());
        if (jdbc.update("update loyalty_rewards set status = ? where id = ?", status, id) == 0) throw ApiException.notFound("REWARD_NOT_FOUND", "Reward not found");
        return jdbc.queryForObject("select * from loyalty_rewards where id = ?", REWARD, id);
    }

    /** Spends points first-in-first-out and issues a coupon. A repeated request with the same key returns the original redemption. */
    public Redemption redeem(UUID userId, UUID rewardId, String key) {
        Reward rw = jdbc.query("select * from loyalty_rewards where id = ?", REWARD, rewardId).stream().findFirst().orElseThrow(() -> ApiException.notFound("REWARD_NOT_FOUND", "Reward not found"));
        if (!"ACTIVE".equals(rw.status())) throw ApiException.conflict("REWARD_INACTIVE", "This reward is no longer available");
        UUID acc = accountId(userId); String ref = "REDEEM:" + key;
        List<Redemption> prior = jdbc.query("select r.id, r.points, r.coupon_code, rw.name, rw.value, rw.valid_days, r.created_at from loyalty_redemptions r join loyalty_transactions t on t.id = r.transaction_id join loyalty_rewards rw on rw.id = r.reward_id where t.account_id = ? and t.reference = ?",
                (r, i) -> new Redemption(r.getObject("id", UUID.class), r.getString("name"), r.getInt("points"), r.getString("coupon_code"), r.getBigDecimal("value"), r.getTimestamp("created_at").toInstant().plus(Duration.ofDays(r.getInt("valid_days"))), 0), acc, ref);
        if (!prior.isEmpty()) { Redemption p = prior.get(0); return new Redemption(p.id(), p.rewardName(), p.points(), p.couponCode(), p.value(), p.validTo(), account(userId).pointsBalance()); }
        if (jdbc.queryForObject("select points_balance from loyalty_accounts where id = ?", Integer.class, acc) < rw.pointsCost()) throw ApiException.conflict("INSUFFICIENT_POINTS", "You need " + rw.pointsCost() + " points for this reward");
        String code = "LOY" + String.format("%09d", Math.abs(RNG.nextLong() % 1_000_000_000L));
        Map<?, ?> issued = pricing.post("/api/internal/pricing/coupons/issue", Map.of("code", code, "amount", rw.value(), "validDays", rw.validDays(), "description", "Loyalty reward: " + rw.name()), Map.class);   // unused if the spend below fails: single-use, random, expires
        Instant validTo = Instant.parse(String.valueOf(issued.get("validTo")));
        UUID txId = UUID.randomUUID();
        try {
            tx.executeWithoutResult(s -> {
                int n = jdbc.update("update loyalty_accounts set points_balance = points_balance - ?, updated_at = now() where id = ? and points_balance >= ? and status = 'ACTIVE'", rw.pointsCost(), acc, rw.pointsCost());   // guarded: never below zero
                if (n != 1) throw ApiException.conflict("INSUFFICIENT_POINTS", "You need " + rw.pointsCost() + " points for this reward");
                jdbc.update("insert into loyalty_transactions (id, account_id, type, points, status, reference, note, posted_at) values (?, ?, 'REDEEM', ?, 'POSTED', ?, ?, now())", txId, acc, -rw.pointsCost(), ref, "Redeemed: " + rw.name());
                int need = rw.pointsCost();   // consume the oldest unspent earns first
                for (Map<String, Object> e : jdbc.queryForList("select id, remaining from loyalty_transactions where account_id = ? and type = 'EARN' and status = 'POSTED' and remaining > 0 order by expires_at, posted_at for update", acc)) {
                    if (need <= 0) break; int take = Math.min(need, (Integer) e.get("remaining")); jdbc.update("update loyalty_transactions set remaining = remaining - ? where id = ?", take, e.get("id")); need -= take;
                }
                jdbc.update("insert into loyalty_redemptions (account_id, reward_id, transaction_id, points, coupon_code) values (?,?,?,?,?)", acc, rewardId, txId, rw.pointsCost(), code);
                outbox(txId, "LoyaltyPointsRedeemed", new LinkedHashMap<>(Map.of("userId", userId.toString(), "points", rw.pointsCost(), "reward", rw.name())));
            });
        } catch (DuplicateKeyException dup) {
            // A parallel request of this customer with the same key won: answer with its result.
            // (The unique reference spans all accounts, so a key already used by ANOTHER customer must not be retried: it would never find a replay and would loop forever.)
            if (jdbc.queryForObject("select count(*) from loyalty_transactions where account_id = ? and reference = ?", Long.class, acc, ref) > 0) return redeem(userId, rewardId, key);
            throw ApiException.conflict("IDEMPOTENCY_KEY_IN_USE", "This Idempotency-Key has already been used; send a new one");
        }
        return new Redemption(txId, rw.name(), rw.pointsCost(), code, rw.value(), validTo, account(userId).pointsBalance());
    }

    // ---- admin ----
    public Map<String, Object> accountForAdmin(AuthUser u, UUID userId) {
        require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER"));
        return Map.of("account", account(userId), "transactions", transactions(userId, null, 0, 20));
    }
    public Account adjust(AuthUser u, UUID userId, int points, String reason) {
        require(u, "MANAGE_PLATFORM_CONFIG", Map.of()); UUID acc = accountId(userId);
        tx.executeWithoutResult(s -> {
            if (points < 0 && jdbc.update("update loyalty_accounts set points_balance = points_balance + ?, updated_at = now() where id = ? and points_balance >= ?", points, acc, -points) != 1) throw ApiException.conflict("INSUFFICIENT_POINTS", "The customer only has " + jdbc.queryForObject("select points_balance from loyalty_accounts where id = ?", Integer.class, acc) + " points");
            if (points > 0) jdbc.update("update loyalty_accounts set points_balance = points_balance + ?, lifetime_points = lifetime_points + ?, updated_at = now() where id = ?", points, points, acc);
            jdbc.update("insert into loyalty_transactions (account_id, type, points, remaining, status, reference, note, created_by, posted_at, expires_at) values (?, 'ADJUST', ?, ?, 'POSTED', ?, ?, ?, now(), ?)", acc, points, Math.max(points, 0), "ADJUST:" + UUID.randomUUID(), reason, u.userId().toString(), points > 0 ? java.sql.Timestamp.from(Instant.now().plus(Duration.ofDays(expiryDays()))) : null);
            outbox(acc, "LoyaltyPointsAdjusted", new LinkedHashMap<>(Map.of("userId", userId.toString(), "points", points, "by", u.userId().toString())));
        });
        return account(userId);
    }
    public Map<String, Object> stats(AuthUser u) {
        require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER"));
        return Map.of("accounts", jdbc.queryForObject("select count(*) from loyalty_accounts", Long.class), "pointsOutstanding", jdbc.queryForObject("select coalesce(sum(points_balance),0) from loyalty_accounts", Long.class),
                "pointsEarned", jdbc.queryForObject("select coalesce(sum(points),0) from loyalty_transactions where type = 'EARN' and status = 'POSTED'", Long.class), "pointsRedeemed", jdbc.queryForObject("select coalesce(-sum(points),0) from loyalty_transactions where type = 'REDEEM'", Long.class),
                "pointsExpired", jdbc.queryForObject("select coalesce(-sum(points),0) from loyalty_transactions where type = 'EXPIRE'", Long.class), "pendingPoints", jdbc.queryForObject("select coalesce(sum(points),0) from loyalty_transactions where type = 'EARN' and status = 'PENDING'", Long.class));
    }
    /** Admin look-up by user id prefix or exact id; paged. */
    public PageResult<Map<String, Object>> accounts(AuthUser u, String q, int page, int size) {
        require(u, "MANAGE_USERS", Map.of("target.userType", "CUSTOMER")); int sz = Math.min(Math.max(size, 1), 50), pg = Math.max(page, 0); String s = q == null || q.isBlank() ? null : q.trim() + "%";
        long total = jdbc.queryForObject("select count(*) from loyalty_accounts where (?::text is null or user_id::text like ?)", Long.class, s, s);
        return new PageResult<>(jdbc.queryForList("select id, user_id as \"userId\", points_balance as \"pointsBalance\", lifetime_points as \"lifetimePoints\", status from loyalty_accounts where (?::text is null or user_id::text like ?) order by lifetime_points desc limit ? offset ?", s, s, sz, pg * sz), pg, sz, total, (int) Math.ceil(total / (double) sz));
    }
}
