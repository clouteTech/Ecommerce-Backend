package com.shop.settlement.domain;

import com.shop.settlement.SettlementDbSupport;
import com.shop.settlement.domain.Entities.*;
import com.shop.settlement.domain.repo.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Entity mapping and repository queries against the real schema. Hibernate runs with ddl-auto=validate (as in production), so the context
 * itself failing to start would mean an entity no longer matches the migration. Every constraint the money logic relies on is exercised.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SettlementRepositoryTest extends SettlementDbSupport {
    @Autowired RuleRepository rules;
    @Autowired CommissionRepository commissions;
    @Autowired SettlementRepository settlements;
    @Autowired PayoutRepository payouts;
    @Autowired AppliedRepository applied;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void clean() { wipe(jdbc); }

    private Rule rule(String scope, String value, String rate, String status) {
        Rule r = new Rule(); r.setId(UUID.randomUUID()); r.setScopeType(scope); r.setScopeValue(value); r.setRatePercent(new BigDecimal(rate)); r.setStatus(status); return r;
    }
    private Settlement settlement(String seller, String status) {
        Settlement s = new Settlement(); s.setId(UUID.randomUUID()); s.setSellerId(seller); s.setPeriodStart(Instant.parse("2026-01-01T00:00:00Z")); s.setPeriodEnd(Instant.parse("2026-01-31T00:00:00Z"));
        s.setGrossTotal(new BigDecimal("100.00")); s.setCommissionTotal(new BigDecimal("10.00")); s.setRefundTotal(BigDecimal.ZERO); s.setNetPayable(new BigDecimal("90.00")); s.setStatus(status); return settlements.saveAndFlush(s);
    }
    private Commission commission(String seller, UUID item, String gross, UUID settlement) {
        Commission c = new Commission(); c.setId(UUID.randomUUID()); c.setSellerId(seller); c.setOrderId(UUID.randomUUID()); c.setOrderItemId(item); c.setGrossAmount(new BigDecimal(gross)); c.setCommissionRate(new BigDecimal("10.00"));
        c.setCommissionAmount(new BigDecimal(gross).multiply(new BigDecimal("0.10"))); c.setNetAmount(new BigDecimal(gross).multiply(new BigDecimal("0.90"))); c.setOrderNumber("ORD-" + item.toString().substring(0, 6)); c.setSku("SKU-1"); c.setSettlementId(settlement);
        return commissions.saveAndFlush(c);
    }

    @Test
    void anEntityIsStoredAndReadBackWithExactDecimalsAndTimestamps() {
        Rule saved = rules.saveAndFlush(rule("SELLER", "seller-A", "12.50", "ACTIVE"));
        Rule found = rules.findById(saved.getId()).orElseThrow();
        assertEquals(0, new BigDecimal("12.50").compareTo(found.getRatePercent()));
        assertEquals("seller-A", found.getScopeValue());
        assertNotNull(found.getCreatedAt(), "createdAt is stamped on insert");
    }

    @Test
    void ruleLookupPrefersTheRequestedScopeAndStatus() {
        rules.saveAndFlush(rule("GLOBAL", null, "10.00", "ACTIVE"));
        rules.saveAndFlush(rule("SELLER", "seller-B", "7.00", "ACTIVE"));
        rules.saveAndFlush(rule("SELLER", "seller-C", "9.00", "INACTIVE"));
        assertEquals(0, new BigDecimal("7.00").compareTo(rules.findByScopeTypeAndScopeValueAndStatus("SELLER", "seller-B", "ACTIVE").orElseThrow().getRatePercent()));
        assertTrue(rules.findByScopeTypeAndScopeValueAndStatus("SELLER", "seller-C", "ACTIVE").isEmpty(), "an inactive rule is not found as active");
        assertTrue(rules.findByScopeTypeAndScopeValueAndStatus("SELLER", "nobody", "ACTIVE").isEmpty());
        assertEquals(0, new BigDecimal("10.00").compareTo(rules.findFirstByScopeTypeAndStatus("GLOBAL", "ACTIVE").orElseThrow().getRatePercent()));
    }

    @Test
    void rulesAreListedNewestFirst() throws Exception {
        Rule a = rules.saveAndFlush(rule("SELLER", "s1", "5.00", "ACTIVE"));
        Thread.sleep(10);
        Rule b = rules.saveAndFlush(rule("SELLER", "s2", "6.00", "ACTIVE"));
        assertEquals(List.of(b.getId(), a.getId()), rules.findAllByOrderByCreatedAtDesc().stream().map(Rule::getId).toList());
    }

    @Test
    void onlyOneActiveGlobalAndOneActiveRulePerSellerIsPossible() {
        rules.saveAndFlush(rule("GLOBAL", null, "10.00", "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class, () -> rules.saveAndFlush(rule("GLOBAL", null, "11.00", "ACTIVE")));
        rules.saveAndFlush(rule("GLOBAL", null, "11.00", "INACTIVE"));
        rules.saveAndFlush(rule("SELLER", "dup-seller", "5.00", "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class, () -> rules.saveAndFlush(rule("SELLER", "dup-seller", "6.00", "ACTIVE")));
        rules.saveAndFlush(rule("SELLER", "dup-seller", "6.00", "INACTIVE"));
    }

    @Test
    void ruleRateAndScopeAreCheckedByTheDatabase() {
        assertThrows(DataIntegrityViolationException.class, () -> rules.saveAndFlush(rule("GLOBAL", null, "50.01", "ACTIVE")), "above 50 percent");
        assertThrows(DataIntegrityViolationException.class, () -> rules.saveAndFlush(rule("GLOBAL", null, "-0.01", "ACTIVE")), "negative rate");
        assertDoesNotThrow(() -> rules.saveAndFlush(rule("SELLER", "edge-0", "0.00", "ACTIVE")));
        assertDoesNotThrow(() -> rules.saveAndFlush(rule("SELLER", "edge-50", "50.00", "ACTIVE")));
        assertThrows(DataIntegrityViolationException.class, () -> rules.saveAndFlush(rule("SELLER", null, "5.00", "ACTIVE")), "a seller rule needs a seller");
        assertThrows(DataIntegrityViolationException.class, () -> rules.saveAndFlush(rule("GLOBAL", "someone", "5.00", "ACTIVE")), "a global rule has no seller");
        assertThrows(DataIntegrityViolationException.class, () -> rules.saveAndFlush(rule("REGION", null, "5.00", "ACTIVE")));
    }

    @Test
    void aDeliveredItemCanBeCommissionedOnlyOnce() {
        UUID item = UUID.randomUUID();
        commission("seller-1", item, "100.00", null);
        assertTrue(commissions.existsByOrderItemId(item));
        assertFalse(commissions.existsByOrderItemId(UUID.randomUUID()));
        assertThrows(DataIntegrityViolationException.class, () -> commission("seller-1", item, "100.00", null), "a re-run can never double count");
        assertEquals("seller-1", commissions.findByOrderItemId(item).orElseThrow().getSellerId());
    }

    @Test
    void commissionAmountsAreCheckedByTheDatabase() {
        assertThrows(DataIntegrityViolationException.class, () -> commission("seller-2", UUID.randomUUID(), "0.00", null), "gross must be positive");
        Commission c = new Commission(); c.setId(UUID.randomUUID()); c.setSellerId("seller-2"); c.setOrderId(UUID.randomUUID()); c.setOrderItemId(UUID.randomUUID()); c.setGrossAmount(new BigDecimal("10.00"));
        c.setCommissionRate(new BigDecimal("10.00")); c.setCommissionAmount(new BigDecimal("-1.00")); c.setNetAmount(new BigDecimal("11.00")); c.setOrderNumber("O"); c.setSku("S");
        assertThrows(DataIntegrityViolationException.class, () -> commissions.saveAndFlush(c), "commission cannot be negative");
    }

    @Test
    void aCommissionCannotPointAtASettlementThatDoesNotExist() {
        assertThrows(DataIntegrityViolationException.class, () -> commission("seller-3", UUID.randomUUID(), "50.00", UUID.randomUUID()));
    }

    @Test
    void searchFiltersBySellerAndStatusAndTreatsEmptyAsAll() {
        settlement("seller-X", "DRAFT"); settlement("seller-X", "PAID"); Settlement onlyY = settlement("seller-Y", "DRAFT");
        assertEquals(3, settlements.search("", "", PageRequest.of(0, 10)).getTotalElements());
        assertEquals(2, settlements.search("seller-X", "", PageRequest.of(0, 10)).getTotalElements());
        assertEquals(1, settlements.search("seller-X", "PAID", PageRequest.of(0, 10)).getTotalElements());
        assertEquals(2, settlements.search("", "DRAFT", PageRequest.of(0, 10)).getTotalElements());
        assertEquals(0, settlements.search("seller-Z", "", PageRequest.of(0, 10)).getTotalElements());
        assertEquals(List.of(onlyY.getId()), settlements.search("seller-Y", "DRAFT", PageRequest.of(0, 10)).getContent().stream().map(Settlement::getId).toList());
    }

    @Test
    void searchPagesAndOrdersNewestFirst() throws Exception {
        List<UUID> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) { ids.add(settlement("seller-P", "DRAFT").getId()); Thread.sleep(5); }
        var page0 = settlements.search("seller-P", "", PageRequest.of(0, 2));
        assertEquals(5, page0.getTotalElements());
        assertEquals(3, page0.getTotalPages());
        assertEquals(List.of(ids.get(4), ids.get(3)), page0.getContent().stream().map(Settlement::getId).toList());
        assertEquals(1, settlements.search("seller-P", "", PageRequest.of(2, 2)).getContent().size());
        assertTrue(settlements.search("seller-P", "", PageRequest.of(9, 2)).getContent().isEmpty());
    }

    @Test
    void commissionSearchAndUnsettledQueries() {
        Settlement s = settlement("seller-Q", "DRAFT");
        UUID settledItem = UUID.randomUUID(), openItem = UUID.randomUUID();
        commission("seller-Q", settledItem, "100.00", s.getId());
        commission("seller-Q", openItem, "200.00", null);
        commission("seller-R", UUID.randomUUID(), "300.00", null);
        assertEquals(2, commissions.search("seller-Q", "", PageRequest.of(0, 10)).getTotalElements());
        assertEquals(3, commissions.search("", "", PageRequest.of(0, 10)).getTotalElements());
        assertEquals(1, commissions.findBySettlementId(s.getId()).size());
        assertEquals(List.of(openItem), commissions.findBySellerIdAndSettlementIdIsNull("seller-Q").stream().map(Commission::getOrderItemId).toList());
        assertEquals(java.util.Set.of("seller-Q", "seller-R"), new java.util.HashSet<>(commissions.sellersWithUnsettled()));
    }

    @Test
    void aSettlementPeriodMustEndAfterItStarts() {
        Settlement s = new Settlement(); s.setId(UUID.randomUUID()); s.setSellerId("seller-T"); s.setPeriodStart(Instant.parse("2026-02-01T00:00:00Z")); s.setPeriodEnd(Instant.parse("2026-02-01T00:00:00Z"));
        s.setGrossTotal(BigDecimal.ZERO); s.setCommissionTotal(BigDecimal.ZERO); s.setRefundTotal(BigDecimal.ZERO); s.setNetPayable(BigDecimal.ZERO);
        assertThrows(DataIntegrityViolationException.class, () -> settlements.saveAndFlush(s));
    }

    @Test
    void aSettlementStatusOutsideTheWorkflowIsRefused() {
        assertThrows(DataIntegrityViolationException.class, () -> settlement("seller-U", "CANCELLED"));
        for (String ok : List.of("DRAFT", "APPROVED", "PAID", "VOID")) assertDoesNotThrow(() -> settlement("seller-U", ok), ok);
        assertEquals(1, settlements.countByStatus("VOID"));
        assertEquals(1, settlements.countByStatus("PAID"));
    }

    @Test
    void oneSettlementHasAtMostOnePayoutAndItMustBePositive() {
        Settlement s = settlement("seller-V", "APPROVED");
        Payout p = new Payout(); p.setId(UUID.randomUUID()); p.setSettlementId(s.getId()); p.setSellerId("seller-V"); p.setAmount(new BigDecimal("90.00"));
        payouts.saveAndFlush(p);
        assertEquals("PENDING", payouts.findBySettlementId(s.getId()).orElseThrow().getStatus());
        Payout again = new Payout(); again.setId(UUID.randomUUID()); again.setSettlementId(s.getId()); again.setSellerId("seller-V"); again.setAmount(new BigDecimal("1.00"));
        assertThrows(DataIntegrityViolationException.class, () -> payouts.saveAndFlush(again));
        Settlement s2 = settlement("seller-V", "APPROVED");
        Payout zero = new Payout(); zero.setId(UUID.randomUUID()); zero.setSettlementId(s2.getId()); zero.setSellerId("seller-V"); zero.setAmount(BigDecimal.ZERO);
        assertThrows(DataIntegrityViolationException.class, () -> payouts.saveAndFlush(zero), "a payout of nothing is not a payout");
    }

    @Test
    void payoutsListForASellerNewestFirstAndForEveryone() throws Exception {
        for (String seller : List.of("seller-W", "seller-W", "seller-Z")) {
            Settlement s = settlement(seller, "APPROVED");
            Payout p = new Payout(); p.setId(UUID.randomUUID()); p.setSettlementId(s.getId()); p.setSellerId(seller); p.setAmount(new BigDecimal("5.00")); payouts.saveAndFlush(p);
            Thread.sleep(5);
        }
        assertEquals(2, payouts.findBySellerIdOrderByCreatedAtDesc("seller-W", PageRequest.of(0, 10)).getTotalElements());
        assertEquals(3, payouts.findAllByOrderByCreatedAtDesc(PageRequest.of(0, 10)).getTotalElements());
        assertEquals(0, payouts.findBySellerIdOrderByCreatedAtDesc("nobody", PageRequest.of(0, 10)).getTotalElements());
    }

    @Test
    void aRefundIsAppliedOncePerRefundAndItem() {
        UUID refund = UUID.randomUUID(), item = UUID.randomUUID(), otherItem = UUID.randomUUID();
        Applied a = new Applied(); a.setKey(new AppliedKey(refund, item)); a.setAmount(new BigDecimal("25.00"));
        applied.saveAndFlush(a);
        assertTrue(applied.existsById(new AppliedKey(refund, item)));
        assertFalse(applied.existsById(new AppliedKey(refund, otherItem)), "the same refund can touch another item");
        assertFalse(applied.existsById(new AppliedKey(UUID.randomUUID(), item)));
        assertEquals(1, applied.findBySettlementIdIsNull().size());
        assertEquals(new AppliedKey(refund, item), new AppliedKey(refund, item));
        assertEquals(new AppliedKey(refund, item).hashCode(), new AppliedKey(refund, item).hashCode());
        assertNotEquals(new AppliedKey(refund, item), new AppliedKey(refund, otherItem));
    }

    @Test
    void appliedRefundsFollowTheirSettlement() {
        Settlement s = settlement("seller-AA", "DRAFT");
        UUID item = UUID.randomUUID();
        Applied a = new Applied(); a.setKey(new AppliedKey(UUID.randomUUID(), item)); a.setAmount(new BigDecimal("10.00")); a.setSettlementId(s.getId()); applied.saveAndFlush(a);
        assertEquals(1, applied.findBySettlementId(s.getId()).size());
        assertTrue(applied.findBySettlementIdIsNull().isEmpty());
        assertEquals(0, applied.findBySettlementId(UUID.randomUUID()).size());
    }
}
