package com.shop.settlement.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.settlement.config.AppProps;
import com.shop.settlement.domain.Entities.*;
import com.shop.settlement.domain.repo.*;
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
import java.util.*;
import java.util.stream.Collectors;

/**
 * Seller settlement. All arithmetic is BigDecimal (scale 2, HALF_UP):
 *   commission = line value x rate / 100
 *   net payable = gross delivered - refunds - (commission earned - commission given back on refunds)
 * The unique constraint on seller_commissions.order_item_id and the settlement_refund_applied key make every run idempotent.
 */
@Service
public class SettlementService {
    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private final RuleRepository rules; private final CommissionRepository commissions; private final SettlementRepository settlements; private final PayoutRepository payouts; private final AppliedRepository applied;
    private final InternalClient authz, orders, returns, seller; private final AppProps props; private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final com.shop.common.client.ConfigLookup config;

    public SettlementService(RuleRepository rules, CommissionRepository commissions, SettlementRepository settlements, PayoutRepository payouts, AppliedRepository applied, @Qualifier("authzClient") InternalClient authz,
                             @Qualifier("orderClient") InternalClient orders, @Qualifier("returnsClient") InternalClient returns, @Qualifier("sellerClient") InternalClient seller, AppProps props, JdbcTemplate jdbc, TransactionTemplate tx, com.shop.common.client.ConfigLookup config) {
        this.config = config; this.rules = rules; this.commissions = commissions; this.settlements = settlements; this.payouts = payouts; this.applied = applied; this.authz = authz; this.orders = orders; this.returns = returns; this.seller = seller; this.props = props; this.jdbc = jdbc; this.tx = tx;
    }

    record Decision(boolean allowed, String reason, String policy) {}
    record SellerRef(UUID sellerId) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}
    public record SettlementView(Settlement settlement, List<Commission> commissions, Payout payout) {}
    static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }
    <T> PageResult<T> pg(Page<T> p) { return new PageResult<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages()); }

    void require(AuthUser u, String permission) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", permission, "context", Map.of("request.method", "GET")), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the " + permission + " permission");
    }
    String sellerId(AuthUser u) { require(u, "VIEW_OWN_SETTLEMENTS"); return seller.get("/api/internal/seller/by-user/" + u.userId(), SellerRef.class).sellerId().toString(); }
    void outbox(UUID id, String type, String payload) { jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, type, payload); }

    // ---- commission rules ----
    public BigDecimal rateFor(String sellerId) {
        return rules.findByScopeTypeAndScopeValueAndStatus("SELLER", sellerId, "ACTIVE").or(() -> rules.findFirstByScopeTypeAndStatus("GLOBAL", "ACTIVE")).map(Rule::getRatePercent).orElse(props.defaultCommissionPercent());
    }
    public List<Rule> ruleList(AuthUser u) { require(u, "VIEW_REPORTS"); return rules.findAllByOrderByCreatedAtDesc(); }
    public Rule createRule(AuthUser u, String scopeType, String scopeValue, BigDecimal rate) {
        require(u, "MANAGE_REFUNDS");
        if ("GLOBAL".equals(scopeType) && rules.findFirstByScopeTypeAndStatus("GLOBAL", "ACTIVE").isPresent()) throw ApiException.conflict("RULE_EXISTS", "There is already an active global rule; deactivate it first");
        if ("SELLER".equals(scopeType)) { if (scopeValue == null || scopeValue.isBlank()) throw ApiException.badRequest("SELLER_REQUIRED", "Choose a seller"); if (rules.findByScopeTypeAndScopeValueAndStatus("SELLER", scopeValue, "ACTIVE").isPresent()) throw ApiException.conflict("RULE_EXISTS", "This seller already has an active rule"); }
        Rule r = new Rule(); r.setId(UUID.randomUUID()); r.setScopeType(scopeType); r.setScopeValue("GLOBAL".equals(scopeType) ? null : scopeValue); r.setRatePercent(money(rate)); r.setCreatedBy(u.userId()); return rules.save(r);
    }
    public Rule setRuleStatus(AuthUser u, UUID id, String status) { require(u, "MANAGE_REFUNDS"); Rule r = rules.findById(id).orElseThrow(() -> ApiException.notFound("RULE_NOT_FOUND", "Rule not found")); r.setStatus(status); try { return rules.saveAndFlush(r); } catch (org.springframework.dao.DataIntegrityViolationException e) { throw ApiException.conflict("RULE_EXISTS", "Another active rule already covers this scope"); } }

    // ---- settlement run ----
    public record RunResult(int newCommissions, int refundsApplied, List<Settlement> settlements) {}

    /** What a run would use right now: how many days a delivered item is held, and the latest delivery time that can be settled. No side effects. */
    public record HoldInfo(int holdDays, Instant settleDeliveredBefore) {}
    public HoldInfo hold(AuthUser u) { require(u, "MANAGE_REFUNDS"); int d = Math.max(0, config.integer("settlement.hold_days", 7)); return new HoldInfo(d, Instant.now().minus(java.time.Duration.ofDays(d))); }

    public RunResult run(AuthUser u, Instant from, Instant to) {
        require(u, "MANAGE_REFUNDS");
        if (!to.isAfter(from)) throw ApiException.badRequest("INVALID_PERIOD", "The period end must be after its start");
        // PDF step 23: a seller is settled only after the return window has passed, so a later return can never claw back paid money.
        // Items delivered after (now - hold days) stay uncommissioned and are picked up by a later run.
        HoldInfo h = hold(u); Instant cutoff = h.settleDeliveredBefore();
        Instant effectiveTo = to.isBefore(cutoff) ? to : cutoff;
        JsonNode delivered = effectiveTo.isAfter(from) ? orders.get("/api/internal/orders/delivered-items?from=" + from + "&to=" + effectiveTo, JsonNode.class) : com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
        JsonNode refundRows = returns.get("/api/internal/returns/refunds?from=" + Instant.EPOCH + "&to=" + to, JsonNode.class);
        int[] counts = new int[2]; List<Settlement> made = new ArrayList<>();
        tx.executeWithoutResult(st -> {
            for (JsonNode i : delivered) {
                UUID oi = UUID.fromString(i.get("orderItemId").asText()); if (commissions.existsByOrderItemId(oi)) continue;
                String sid = i.get("sellerId").asText(); BigDecimal gross = money(new BigDecimal(i.get("lineTotal").asText())); if (gross.signum() <= 0) continue;
                BigDecimal rate = rateFor(sid), comm = money(gross.multiply(rate).divide(HUNDRED, 6, RoundingMode.HALF_UP));
                Commission c = new Commission(); c.setId(UUID.randomUUID()); c.setSellerId(sid); c.setOrderId(UUID.fromString(i.get("orderId").asText())); c.setOrderItemId(oi); c.setGrossAmount(gross); c.setCommissionRate(rate); c.setCommissionAmount(comm); c.setNetAmount(gross.subtract(comm));
                c.setOrderNumber(i.get("orderNumber").asText()); c.setSku(i.get("sku").asText()); commissions.save(c); counts[0]++;
            }
            commissions.flush();
            for (JsonNode r : refundRows) { // every completed refund, ever; the applied-key makes this idempotent
                UUID refund = UUID.fromString(r.get("refundId").asText()), oi = UUID.fromString(r.get("orderItemId").asText()); AppliedKey key = new AppliedKey(refund, oi);
                if (applied.existsById(key)) continue;
                Commission c = commissions.findByOrderItemId(oi).orElse(null); if (c == null) continue; // item not commissioned yet: picked up by a later run
                BigDecimal amt = money(new BigDecimal(r.get("amount").asText())), reversed = money(amt.multiply(c.getCommissionRate()).divide(HUNDRED, 6, RoundingMode.HALF_UP));
                c.setRefundedAmount(c.getRefundedAmount().add(amt)); c.setCommissionReversed(c.getCommissionReversed().add(reversed)); commissions.save(c);
                Applied a = new Applied(); a.setKey(key); a.setAmount(amt); applied.save(a); counts[1]++;
            }
            applied.flush();
            Map<String, List<Commission>> bySeller = commissions.findAll().stream().filter(c -> c.getSettlementId() == null).collect(Collectors.groupingBy(Commission::getSellerId));
            Map<String, List<Applied>> refBySeller = new HashMap<>();
            for (Applied a : applied.findBySettlementIdIsNull()) commissions.findByOrderItemId(a.getKey().getOrderItemId()).ifPresent(c -> refBySeller.computeIfAbsent(c.getSellerId(), k -> new ArrayList<>()).add(a));
            Set<String> sellers = new TreeSet<>(bySeller.keySet()); sellers.addAll(refBySeller.keySet());
            for (String sid : sellers) {
                List<Commission> cs = bySeller.getOrDefault(sid, List.of()); List<Applied> rs = refBySeller.getOrDefault(sid, List.of());
                BigDecimal gross = cs.stream().map(Commission::getGrossAmount).reduce(BigDecimal.ZERO, BigDecimal::add), comm = cs.stream().map(Commission::getCommissionAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal ref = rs.stream().map(Applied::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add), back = BigDecimal.ZERO;
                for (Applied a : rs) { Commission c = commissions.findByOrderItemId(a.getKey().getOrderItemId()).orElseThrow(); back = back.add(money(a.getAmount().multiply(c.getCommissionRate()).divide(HUNDRED, 6, RoundingMode.HALF_UP))); }
                Settlement s = new Settlement(); s.setId(UUID.randomUUID()); s.setSellerId(sid); s.setPeriodStart(from); s.setPeriodEnd(to); s.setGrossTotal(gross); s.setRefundTotal(ref); s.setCommissionTotal(money(comm.subtract(back)));
                s.setNetPayable(money(gross.subtract(ref).subtract(s.getCommissionTotal()))); settlements.save(s); settlements.flush();
                cs.forEach(c -> { c.setSettlementId(s.getId()); commissions.save(c); }); rs.forEach(a -> { a.setSettlementId(s.getId()); applied.save(a); }); made.add(s);
                outbox(s.getId(), "SettlementCreated", "{\"settlementId\":\"" + s.getId() + "\",\"sellerId\":\"" + sid + "\",\"net\":" + s.getNetPayable().toPlainString() + "}");
            }
        });
        return new RunResult(counts[0], counts[1], made);
    }

    // ---- workflow ----
    public SettlementView approve(AuthUser u, UUID id) {
        require(u, "MANAGE_REFUNDS");
        tx.executeWithoutResult(st -> {
            Settlement s = settlements.findById(id).orElseThrow(() -> ApiException.notFound("SETTLEMENT_NOT_FOUND", "Settlement not found"));
            if (!"DRAFT".equals(s.getStatus())) throw ApiException.conflict("NOT_DRAFT", "Only draft settlements can be approved");
            s.setStatus("APPROVED"); s.setApprovedBy(u.userId()); s.setApprovedAt(Instant.now()); settlements.save(s);
            commissions.findBySettlementId(id).forEach(c -> { c.setStatus("SETTLED"); commissions.save(c); });
            if (s.getNetPayable().signum() > 0) { Payout p = new Payout(); p.setId(UUID.randomUUID()); p.setSettlementId(id); p.setSellerId(s.getSellerId()); p.setAmount(s.getNetPayable()); payouts.save(p); }
            outbox(id, "SettlementApproved", "{\"settlementId\":\"" + id + "\",\"sellerId\":\"" + s.getSellerId() + "\"}");
        });
        return one(id);
    }

    /** Records that the bank transfer was made. The platform does not move money itself: the reference comes from the finance team's bank transfer. */
    public SettlementView markPaid(AuthUser u, UUID id, String bankRef) {
        require(u, "MANAGE_REFUNDS");
        tx.executeWithoutResult(st -> {
            Settlement s = settlements.findById(id).orElseThrow(() -> ApiException.notFound("SETTLEMENT_NOT_FOUND", "Settlement not found"));
            if (!"APPROVED".equals(s.getStatus())) throw ApiException.conflict("NOT_APPROVED", "Only approved settlements can be paid");
            Payout p = payouts.findBySettlementId(id).orElse(null);
            if (p != null) { p.setStatus("PAID"); p.setBankRef(bankRef); p.setPaidAt(Instant.now()); payouts.save(p); }
            s.setStatus("PAID"); settlements.save(s); outbox(id, "PayoutCompleted", "{\"settlementId\":\"" + id + "\",\"sellerId\":\"" + s.getSellerId() + "\"}");
        });
        return one(id);
    }

    public SettlementView voidDraft(AuthUser u, UUID id) {
        require(u, "MANAGE_REFUNDS");
        tx.executeWithoutResult(st -> {
            Settlement s = settlements.findById(id).orElseThrow(() -> ApiException.notFound("SETTLEMENT_NOT_FOUND", "Settlement not found"));
            if (!"DRAFT".equals(s.getStatus())) throw ApiException.conflict("NOT_DRAFT", "Only draft settlements can be voided");
            commissions.findBySettlementId(id).forEach(c -> { c.setSettlementId(null); commissions.save(c); }); applied.findBySettlementId(id).forEach(a -> { a.setSettlementId(null); applied.save(a); }); s.setStatus("VOID"); settlements.save(s);
        });
        return one(id);
    }

    SettlementView one(UUID id) { Settlement s = settlements.findById(id).orElseThrow(() -> ApiException.notFound("SETTLEMENT_NOT_FOUND", "Settlement not found")); return new SettlementView(s, commissions.findBySettlementId(id), payouts.findBySettlementId(id).orElse(null)); }

    // ---- reads ----
    public PageResult<Settlement> adminSettlements(AuthUser u, String seller, String status, int page, int size) { require(u, "VIEW_REPORTS"); return pg(settlements.search(seller == null ? "" : seller, status == null ? "" : status, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)))); }
    public SettlementView adminOne(AuthUser u, UUID id) { require(u, "VIEW_REPORTS"); return one(id); }
    public PageResult<Commission> adminCommissions(AuthUser u, String seller, String status, int page, int size) { require(u, "VIEW_REPORTS"); return pg(commissions.search(seller == null ? "" : seller, status == null ? "" : status, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)))); }
    public PageResult<Payout> adminPayouts(AuthUser u, int page, int size) { require(u, "VIEW_REPORTS"); return pg(payouts.findAllByOrderByCreatedAtDesc(PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)))); }

    public Map<String, Object> platformReport(AuthUser u) {
        require(u, "VIEW_REPORTS");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("commissionEarned", sum("select coalesce(sum(commission_amount - commission_reversed),0) from seller_commissions"));
        m.put("grossDelivered", sum("select coalesce(sum(gross_amount),0) from seller_commissions"));
        m.put("refundsApplied", sum("select coalesce(sum(refunded_amount),0) from seller_commissions"));
        m.put("payablePending", sum("select coalesce(sum(net_payable),0) from seller_settlements where status in ('DRAFT','APPROVED') and net_payable > 0"));
        m.put("paidOut", sum("select coalesce(sum(amount),0) from seller_payouts where status = 'PAID'"));
        Map<String, Long> by = new LinkedHashMap<>(); for (String s : List.of("DRAFT", "APPROVED", "PAID", "VOID")) by.put(s.toLowerCase(), settlements.countByStatus(s)); m.put("settlementsByStatus", by);
        m.put("bySeller", jdbc.queryForList("select seller_id as \"sellerId\", sum(gross_amount) as gross, sum(commission_amount - commission_reversed) as commission, sum(refunded_amount) as refunds from seller_commissions group by seller_id order by sum(gross_amount) desc limit 20"));
        return m;
    }
    BigDecimal sum(String sql) { BigDecimal v = jdbc.queryForObject(sql, BigDecimal.class); return money(v == null ? BigDecimal.ZERO : v); }

    // ---- seller ----
    public Map<String, Object> sellerSummary(AuthUser u) {
        String sid = sellerId(u); Map<String, Object> m = new LinkedHashMap<>();
        m.put("rate", rateFor(sid));
        m.put("earnedNotSettled", money(jdbc.queryForObject("select coalesce(sum(gross_amount - commission_amount - refunded_amount + commission_reversed),0) from seller_commissions where seller_id = ? and settlement_id is null", BigDecimal.class, sid)));
        m.put("grossDelivered", money(jdbc.queryForObject("select coalesce(sum(gross_amount),0) from seller_commissions where seller_id = ?", BigDecimal.class, sid)));
        m.put("commissionPaid", money(jdbc.queryForObject("select coalesce(sum(commission_amount - commission_reversed),0) from seller_commissions where seller_id = ?", BigDecimal.class, sid)));
        m.put("refunds", money(jdbc.queryForObject("select coalesce(sum(refunded_amount),0) from seller_commissions where seller_id = ?", BigDecimal.class, sid)));
        m.put("awaitingPayout", money(jdbc.queryForObject("select coalesce(sum(net_payable),0) from seller_settlements where seller_id = ? and status in ('DRAFT','APPROVED') and net_payable > 0", BigDecimal.class, sid)));
        m.put("paidOut", money(jdbc.queryForObject("select coalesce(sum(amount),0) from seller_payouts where seller_id = ? and status = 'PAID'", BigDecimal.class, sid)));
        return m;
    }
    public PageResult<Commission> sellerCommissions(AuthUser u, int page, int size) { return pg(commissions.search(sellerId(u), "", PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)))); }
    public PageResult<Settlement> sellerSettlements(AuthUser u, int page, int size) { return pg(settlements.search(sellerId(u), "", PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)))); }
    public SettlementView sellerOne(AuthUser u, UUID id) { String sid = sellerId(u); SettlementView v = one(id); if (!v.settlement().getSellerId().equals(sid)) throw ApiException.notFound("SETTLEMENT_NOT_FOUND", "Settlement not found"); return v; }
    public PageResult<Payout> sellerPayouts(AuthUser u, int page, int size) { return pg(payouts.findBySellerIdOrderByCreatedAtDesc(sellerId(u), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)))); }
}
