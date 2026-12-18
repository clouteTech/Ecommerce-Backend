package com.shop.settlement.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.shop.common.client.ConfigLookup;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.settlement.SettlementDbSupport;
import com.shop.settlement.config.AppProps;
import com.shop.settlement.domain.Entities.*;
import com.shop.settlement.domain.repo.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.*;

/**
 * The money rules, with real repositories on real PostgreSQL. Only the other services (orders, returns, sellers, authorization) are mocked.
 * Every test starts from an empty finance database and uses figures that can be checked by hand.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SettlementServiceTest extends SettlementDbSupport {
    static final ObjectMapper JSON = new ObjectMapper();
    static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z"), TO = Instant.parse("2026-01-31T00:00:00Z");

    @Autowired RuleRepository rules;
    @Autowired CommissionRepository commissions;
    @Autowired SettlementRepository settlements;
    @Autowired PayoutRepository payouts;
    @Autowired AppliedRepository applied;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager ptm;

    InternalClient authz = mock(InternalClient.class), orders = mock(InternalClient.class), returns = mock(InternalClient.class), seller = mock(InternalClient.class);
    ConfigLookup config = mock(ConfigLookup.class);
    SettlementService svc;
    final Set<String> granted = new HashSet<>(Set.of("VIEW_REPORTS", "MANAGE_REFUNDS", "VIEW_OWN_SETTLEMENTS"));
    final List<String> asked = new ArrayList<>();
    final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
    final ArrayNode deliveredItems = JSON.createArrayNode(), refundRows = JSON.createArrayNode();

    @BeforeEach
    void setUp() {
        wipe(jdbc);
        asked.clear(); granted.clear(); granted.addAll(Set.of("VIEW_REPORTS", "MANAGE_REFUNDS", "VIEW_OWN_SETTLEMENTS"));
        deliveredItems.removeAll(); refundRows.removeAll();
        AppProps props = new AppProps("unused-secret-unused-secret-unused-1", 900, "internal-key-0123456789", "http://127.0.0.1:1", "http://127.0.0.1:1", "http://127.0.0.1:1", "http://127.0.0.1:1", new BigDecimal("10.00"), false);
        svc = new SettlementService(rules, commissions, settlements, payouts, applied, authz, orders, returns, seller, props, jdbc, new TransactionTemplate(ptm), config);
        when(authz.post(anyString(), any(), eq(SettlementService.Decision.class))).thenAnswer(inv -> {
            String permission = (String) ((Map<?, ?>) inv.getArgument(1)).get("permission"); asked.add(permission);
            return new SettlementService.Decision(granted.contains(permission), "test", "p");
        });
        when(orders.get(startsWith("/api/internal/orders/delivered-items"), eq(JsonNode.class))).thenReturn(deliveredItems);
        when(returns.get(startsWith("/api/internal/returns/refunds"), eq(JsonNode.class))).thenReturn(refundRows);
        when(config.integer("settlement.hold_days", 7)).thenReturn(0);
    }

    // ---- helpers ----

    private UUID deliver(String sellerId, String lineTotal) { return deliver(sellerId, lineTotal, "SKU-" + UUID.randomUUID().toString().substring(0, 4)); }
    private UUID deliver(String sellerId, String lineTotal, String sku) {
        UUID item = UUID.randomUUID();
        deliveredItems.addObject().put("orderItemId", item.toString()).put("orderId", UUID.randomUUID().toString()).put("orderNumber", "ORD-" + item.toString().substring(0, 6)).put("sellerId", sellerId).put("sku", sku).put("lineTotal", lineTotal).put("deliveredAt", "2026-01-10T06:00:00Z");
        return item;
    }
    private UUID refund(UUID item, String amount) { UUID id = UUID.randomUUID(); refundRows.addObject().put("refundId", id.toString()).put("orderItemId", item.toString()).put("amount", amount); return id; }
    private SettlementService.RunResult run() { return svc.run(admin, FROM, TO); }
    private ApiException fails(Runnable r) { return assertThrows(ApiException.class, r::run); }
    private static void eq2(String expected, BigDecimal actual) { assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual); }
    private Settlement only(SettlementService.RunResult r) { assertEquals(1, r.settlements().size()); return r.settlements().get(0); }
    private int count(String sql, Object... a) { return jdbc.queryForObject(sql, Integer.class, a); }

    // ---- commission rules ----

    @Test
    void withNoRulesTheConfiguredDefaultRateApplies() {
        eq2("10.00", svc.rateFor("any-seller"));
    }

    @Test
    void aSellerRuleBeatsTheGlobalRuleWhichBeatsTheDefault() {
        svc.createRule(admin, "GLOBAL", null, new BigDecimal("8.00"));
        svc.createRule(admin, "SELLER", "vip", new BigDecimal("5.00"));
        eq2("5.00", svc.rateFor("vip"));
        eq2("8.00", svc.rateFor("everyone-else"));
    }

    @Test
    void anInactiveRuleNoLongerApplies() {
        Rule global = svc.createRule(admin, "GLOBAL", null, new BigDecimal("8.00"));
        svc.setRuleStatus(admin, global.getId(), "INACTIVE");
        eq2("10.00", svc.rateFor("anyone"));
    }

    @Test
    void ratesAreRoundedToTwoDecimalPlacesHalfUp() {
        eq2("12.35", svc.createRule(admin, "SELLER", "r1", new BigDecimal("12.345")).getRatePercent());
        eq2("12.34", svc.createRule(admin, "SELLER", "r2", new BigDecimal("12.344")).getRatePercent());
    }

    @Test
    void ruleCreationIsValidatedAndDuplicatesAreRefused() {
        svc.createRule(admin, "GLOBAL", "ignored-value", new BigDecimal("9.00"));
        assertNull(rules.findFirstByScopeTypeAndStatus("GLOBAL", "ACTIVE").orElseThrow().getScopeValue(), "a global rule never carries a seller");
        ApiException g = fails(() -> svc.createRule(admin, "GLOBAL", null, new BigDecimal("7.00")));
        assertEquals(HttpStatus.CONFLICT, g.status());
        assertEquals("RULE_EXISTS", g.code());
        assertEquals("SELLER_REQUIRED", fails(() -> svc.createRule(admin, "SELLER", null, new BigDecimal("5.00"))).code());
        assertEquals("SELLER_REQUIRED", fails(() -> svc.createRule(admin, "SELLER", "   ", new BigDecimal("5.00"))).code());
        svc.createRule(admin, "SELLER", "s-dup", new BigDecimal("5.00"));
        assertEquals("RULE_EXISTS", fails(() -> svc.createRule(admin, "SELLER", "s-dup", new BigDecimal("6.00"))).code());
        assertEquals(admin.userId(), rules.findByScopeTypeAndScopeValueAndStatus("SELLER", "s-dup", "ACTIVE").orElseThrow().getCreatedBy());
    }

    @Test
    void theDatabaseRefusesARateAboveFiftyPercent() {
        assertThrows(DataIntegrityViolationException.class, () -> svc.createRule(admin, "SELLER", "greedy", new BigDecimal("50.01")));
        assertDoesNotThrow(() -> svc.createRule(admin, "SELLER", "limit", new BigDecimal("50.00")));
    }

    @Test
    void aRuleCannotBeReactivatedWhileAnotherActiveRuleCoversTheSameScope() {
        Rule old = svc.createRule(admin, "GLOBAL", null, new BigDecimal("8.00"));
        svc.setRuleStatus(admin, old.getId(), "INACTIVE");
        svc.createRule(admin, "GLOBAL", null, new BigDecimal("9.00"));
        ApiException e = fails(() -> svc.setRuleStatus(admin, old.getId(), "ACTIVE"));
        assertEquals(HttpStatus.CONFLICT, e.status());
        assertEquals("RULE_EXISTS", e.code());
        assertEquals("RULE_NOT_FOUND", fails(() -> svc.setRuleStatus(admin, UUID.randomUUID(), "ACTIVE")).code());
        assertEquals(2, svc.ruleList(admin).size());
    }

    // ---- commission arithmetic ----

    @Test
    void commissionIsGrossTimesRateAndNetIsWhatTheSellerKeeps() {
        svc.createRule(admin, "SELLER", "sellerA", new BigDecimal("12.50"));
        UUID item = deliver("sellerA", "1000.00");
        SettlementService.RunResult r = run();
        assertEquals(1, r.newCommissions());
        Commission c = commissions.findByOrderItemId(item).orElseThrow();
        eq2("1000.00", c.getGrossAmount());
        eq2("12.50", c.getCommissionRate());
        eq2("125.00", c.getCommissionAmount());
        eq2("875.00", c.getNetAmount());
        assertEquals("EARNED", c.getStatus());
        Settlement s = only(r);
        eq2("1000.00", s.getGrossTotal());
        eq2("125.00", s.getCommissionTotal());
        eq2("875.00", s.getNetPayable());
        eq2("0.00", s.getRefundTotal());
        assertEquals("DRAFT", s.getStatus());
        assertEquals(s.getId(), commissions.findByOrderItemId(item).orElseThrow().getSettlementId());
    }

    @Test
    void commissionsAreRoundedHalfUpToTheNearestPaisa() {
        deliver("sellerR", "999.99");  // 99.999 -> 100.00
        deliver("sellerR", "0.05");    // 0.005 -> 0.01
        deliver("sellerR", "0.04");    // 0.004 -> 0.00
        deliver("sellerR", "33.33");   // 3.333 -> 3.33
        Settlement s = only(run());
        eq2("1033.41", s.getGrossTotal());
        eq2("103.34", s.getCommissionTotal());
        eq2("930.07", s.getNetPayable());
        assertTrue(commissions.findBySellerIdAndSettlementIdIsNull("sellerR").isEmpty(), "every item landed in the settlement");
        assertEquals(List.of("0.00", "0.01", "3.33", "100.00"), commissions.findAll().stream().map(c -> c.getCommissionAmount().toPlainString()).sorted(Comparator.comparing(BigDecimal::new)).toList());
    }

    @Test
    void aZeroPercentRuleTakesNoCommission() {
        svc.createRule(admin, "SELLER", "free", new BigDecimal("0.00"));
        deliver("free", "250.00");
        Settlement s = only(run());
        eq2("0.00", s.getCommissionTotal());
        eq2("250.00", s.getNetPayable());
    }

    @Test
    void itemsWithNoValueAreNotCommissioned() {
        deliver("sellerZ", "0.00");
        deliver("sellerZ", "-5.00");
        SettlementService.RunResult r = run();
        assertEquals(0, r.newCommissions());
        assertTrue(r.settlements().isEmpty());
        assertEquals(0, commissions.count());
    }

    @Test
    void eachSellerGetsItsOwnSettlementInSellerOrder() {
        deliver("seller-b", "200.00");
        deliver("seller-a", "100.00");
        deliver("seller-b", "300.00");
        SettlementService.RunResult r = run();
        assertEquals(3, r.newCommissions());
        assertEquals(List.of("seller-a", "seller-b"), r.settlements().stream().map(Settlement::getSellerId).toList());
        eq2("100.00", r.settlements().get(0).getGrossTotal());
        eq2("500.00", r.settlements().get(1).getGrossTotal());
        assertEquals(2, count("select count(*) from outbox_events where event_type = 'SettlementCreated'"));
    }

    @Test
    void runningTwiceNeverCommissionsTheSameItemOrSettlesTwice() {
        deliver("sellerI", "400.00");
        UUID refundedItem = deliver("sellerI", "100.00");
        refund(refundedItem, "30.00");
        SettlementService.RunResult first = run();
        assertEquals(2, first.newCommissions());
        assertEquals(1, first.refundsApplied());
        SettlementService.RunResult second = run();
        assertEquals(0, second.newCommissions());
        assertEquals(0, second.refundsApplied());
        assertTrue(second.settlements().isEmpty());
        assertEquals(1, settlements.count());
        assertEquals(2, commissions.count());
        assertEquals(1, applied.count());
    }

    // ---- refunds ----

    @Test
    void aRefundReducesTheSellerAndGivesBackTheCommissionOnIt() {
        UUID item = deliver("sellerF", "1000.00");        // 10 percent default: commission 100.00
        refund(item, "200.00");                            // commission given back: 20.00
        SettlementService.RunResult r = run();
        assertEquals(1, r.refundsApplied());
        Settlement s = only(r);
        eq2("1000.00", s.getGrossTotal());
        eq2("200.00", s.getRefundTotal());
        eq2("80.00", s.getCommissionTotal());
        eq2("720.00", s.getNetPayable());
        Commission c = commissions.findByOrderItemId(item).orElseThrow();
        eq2("200.00", c.getRefundedAmount());
        eq2("20.00", c.getCommissionReversed());
    }

    @Test
    void theCommissionGivenBackIsRoundedPerRefund() {
        svc.createRule(admin, "SELLER", "sellerRound", new BigDecimal("12.50"));
        UUID item = deliver("sellerRound", "1000.00");
        refund(item, "33.33");                             // 4.16625 -> 4.17
        Commission c;
        run();
        c = commissions.findByOrderItemId(item).orElseThrow();
        eq2("4.17", c.getCommissionReversed());
    }

    @Test
    void aRefundForAnItemNotYetCommissionedWaitsForALaterRun() {
        UUID item = UUID.randomUUID();
        refundRows.addObject().put("refundId", UUID.randomUUID().toString()).put("orderItemId", item.toString()).put("amount", "50.00");
        SettlementService.RunResult early = run();
        assertEquals(0, early.refundsApplied());
        assertEquals(0, applied.count());
        deliveredItems.addObject().put("orderItemId", item.toString()).put("orderId", UUID.randomUUID().toString()).put("orderNumber", "ORD-LATE").put("sellerId", "sellerL").put("sku", "SKU-L").put("lineTotal", "500.00");
        SettlementService.RunResult later = run();
        assertEquals(1, later.newCommissions());
        assertEquals(1, later.refundsApplied(), "the refund is picked up once the item has been commissioned");
        eq2("500.00", only(later).getGrossTotal());
        eq2("50.00", only(later).getRefundTotal());
    }

    @Test
    void aRefundIsNeverCountedTwiceEvenIfTheReturnsServiceKeepsReportingIt() {
        UUID item = deliver("sellerD", "1000.00");
        refund(item, "100.00");
        run();
        run();
        run();
        eq2("100.00", commissions.findByOrderItemId(item).orElseThrow().getRefundedAmount());
        assertEquals(1, applied.count());
    }

    @Test
    void aRefundAfterTheItemWasAlreadySettledCreatesACorrectionSettlement() {
        UUID item = deliver("sellerC", "1000.00");
        Settlement first = only(run());
        eq2("900.00", first.getNetPayable());
        refundRows.addObject().put("refundId", UUID.randomUUID().toString()).put("orderItemId", item.toString()).put("amount", "100.00");
        SettlementService.RunResult second = run();
        assertEquals(0, second.newCommissions());
        assertEquals(1, second.refundsApplied());
        Settlement correction = only(second);
        eq2("0.00", correction.getGrossTotal());
        eq2("100.00", correction.getRefundTotal());
        eq2("-10.00", correction.getCommissionTotal());
        eq2("-90.00", correction.getNetPayable());
        // the earlier settlement is not rewritten
        eq2("900.00", settlements.findById(first.getId()).orElseThrow().getNetPayable());
    }

    @Test
    void severalRefundsOnOneItemAddUp() {
        UUID item = deliver("sellerM", "1000.00");
        refund(item, "100.00");
        refund(item, "50.00");
        Settlement s = only(run());
        eq2("150.00", s.getRefundTotal());
        eq2("85.00", s.getCommissionTotal());
        eq2("765.00", s.getNetPayable());
        assertEquals(2, applied.count());
    }

    // ---- the hold window ----

    @Test
    void theHoldPeriodComesFromConfigurationAndIsNeverNegative() {
        when(config.integer("settlement.hold_days", 7)).thenReturn(7);
        SettlementService.HoldInfo h = svc.hold(admin);
        assertEquals(7, h.holdDays());
        assertTrue(Duration.between(h.settleDeliveredBefore(), Instant.now().minus(Duration.ofDays(7))).abs().getSeconds() < 5);
        when(config.integer("settlement.hold_days", 7)).thenReturn(-3);
        assertEquals(0, svc.hold(admin).holdDays());
    }

    @Test
    void aRunNeverAsksForItemsDeliveredInsideTheHoldWindow() {
        when(config.integer("settlement.hold_days", 7)).thenReturn(7);
        svc.run(admin, Instant.now().minus(Duration.ofDays(30)), Instant.now().plus(Duration.ofDays(1)));
        ArgumentCaptor<String> uri = ArgumentCaptor.forClass(String.class);
        verify(orders).get(uri.capture(), eq(JsonNode.class));
        Instant requestedTo = Instant.parse(uri.getValue().substring(uri.getValue().indexOf("&to=") + 4));
        assertTrue(requestedTo.isBefore(Instant.now().minus(Duration.ofDays(6))), "the request ends 7 days ago, not now: " + requestedTo);
    }

    @Test
    void aPeriodEntirelyInsideTheHoldWindowFetchesNoItemsAtAll() {
        when(config.integer("settlement.hold_days", 7)).thenReturn(7);
        SettlementService.RunResult r = svc.run(admin, Instant.now().minus(Duration.ofDays(2)), Instant.now());
        assertEquals(0, r.newCommissions());
        verify(orders, never()).get(anyString(), eq(JsonNode.class));
    }

    @Test
    void aPeriodEndingBeforeTheCutoffIsUsedAsRequested() {
        when(config.integer("settlement.hold_days", 7)).thenReturn(7);
        run();
        ArgumentCaptor<String> uri = ArgumentCaptor.forClass(String.class);
        verify(orders).get(uri.capture(), eq(JsonNode.class));
        assertTrue(uri.getValue().endsWith("&to=" + TO));
        assertTrue(uri.getValue().contains("from=" + FROM));
    }

    @Test
    void theRunPeriodMustEndAfterItStarts() {
        assertEquals("INVALID_PERIOD", fails(() -> svc.run(admin, TO, FROM)).code());
        assertEquals("INVALID_PERIOD", fails(() -> svc.run(admin, FROM, FROM)).code());
        verifyNoInteractions(orders, returns);
    }

    // ---- workflow ----

    @Test
    void approvingASettlementSettlesItsCommissionsAndCreatesAPendingPayout() {
        deliver("sellerW", "1000.00");
        Settlement s = only(run());
        SettlementService.SettlementView v = svc.approve(admin, s.getId());
        assertEquals("APPROVED", v.settlement().getStatus());
        assertEquals(admin.userId(), v.settlement().getApprovedBy());
        assertNotNull(v.settlement().getApprovedAt());
        assertTrue(v.commissions().stream().allMatch(c -> "SETTLED".equals(c.getStatus())));
        assertNotNull(v.payout());
        eq2("900.00", v.payout().getAmount());
        assertEquals("PENDING", v.payout().getStatus());
        assertEquals("sellerW", v.payout().getSellerId());
        assertEquals(1, count("select count(*) from outbox_events where event_type = 'SettlementApproved'"));
    }

    @Test
    void aSettlementCanOnlyBeApprovedOnce() {
        deliver("sellerOnce", "100.00");
        Settlement s = only(run());
        svc.approve(admin, s.getId());
        ApiException e = fails(() -> svc.approve(admin, s.getId()));
        assertEquals(HttpStatus.CONFLICT, e.status());
        assertEquals("NOT_DRAFT", e.code());
        assertEquals(1, payouts.count());
        assertEquals("SETTLEMENT_NOT_FOUND", fails(() -> svc.approve(admin, UUID.randomUUID())).code());
    }

    @Test
    void aSettlementWithNothingToPayGetsNoPayout() {
        UUID item = deliver("sellerN", "100.00");
        Settlement first = only(run());
        svc.approve(admin, first.getId());
        refundRows.addObject().put("refundId", UUID.randomUUID().toString()).put("orderItemId", item.toString()).put("amount", "100.00");
        Settlement correction = only(run());
        assertTrue(correction.getNetPayable().signum() < 0);
        assertNull(svc.approve(admin, correction.getId()).payout(), "money is never paid out for a negative balance");
        assertEquals(1, payouts.count());
    }

    @Test
    void payingRecordsTheBankReferenceAndCompletesThePayout() {
        deliver("sellerPay", "1000.00");
        Settlement s = only(run());
        svc.approve(admin, s.getId());
        SettlementService.SettlementView v = svc.markPaid(admin, s.getId(), "UTR-2026-000123");
        assertEquals("PAID", v.settlement().getStatus());
        assertEquals("PAID", v.payout().getStatus());
        assertEquals("UTR-2026-000123", v.payout().getBankRef());
        assertNotNull(v.payout().getPaidAt());
        assertEquals(1, count("select count(*) from outbox_events where event_type = 'PayoutCompleted'"));
    }

    @Test
    void onlyAnApprovedSettlementCanBePaidAndOnlyOnce() {
        deliver("sellerOrder", "100.00");
        Settlement s = only(run());
        ApiException draft = fails(() -> svc.markPaid(admin, s.getId(), "UTR-1111"));
        assertEquals(HttpStatus.CONFLICT, draft.status());
        assertEquals("NOT_APPROVED", draft.code());
        svc.approve(admin, s.getId());
        svc.markPaid(admin, s.getId(), "UTR-1111");
        assertEquals("NOT_APPROVED", fails(() -> svc.markPaid(admin, s.getId(), "UTR-2222")).code());
        assertEquals("UTR-1111", payouts.findBySettlementId(s.getId()).orElseThrow().getBankRef(), "the original reference is kept");
        assertEquals("SETTLEMENT_NOT_FOUND", fails(() -> svc.markPaid(admin, UUID.randomUUID(), "UTR-3333")).code());
    }

    @Test
    void voidingADraftReleasesItsItemsForTheNextRun() {
        UUID item = deliver("sellerV", "500.00");
        refund(item, "50.00");
        Settlement s = only(run());
        SettlementService.SettlementView v = svc.voidDraft(admin, s.getId());
        assertEquals("VOID", v.settlement().getStatus());
        assertTrue(commissions.findBySellerIdAndSettlementIdIsNull("sellerV").size() == 1, "the commission is free again");
        assertEquals(1, applied.findBySettlementIdIsNull().size(), "and so is the refund");
        Settlement again = only(run());
        assertNotEquals(s.getId(), again.getId());
        eq2("500.00", again.getGrossTotal());
        eq2("50.00", again.getRefundTotal());
        assertEquals(1, commissions.count(), "still one commission for the item");
    }

    @Test
    void onlyADraftCanBeVoided() {
        deliver("sellerNoVoid", "100.00");
        Settlement s = only(run());
        svc.approve(admin, s.getId());
        ApiException e = fails(() -> svc.voidDraft(admin, s.getId()));
        assertEquals("NOT_DRAFT", e.code());
        assertEquals("APPROVED", settlements.findById(s.getId()).orElseThrow().getStatus());
        assertEquals("SETTLEMENT_NOT_FOUND", fails(() -> svc.voidDraft(admin, UUID.randomUUID())).code());
    }

    @Test
    void aVoidedSettlementCannotBeApprovedOrPaid() {
        deliver("sellerVoid2", "100.00");
        Settlement s = only(run());
        svc.voidDraft(admin, s.getId());
        assertEquals("NOT_DRAFT", fails(() -> svc.approve(admin, s.getId())).code());
        assertEquals("NOT_APPROVED", fails(() -> svc.markPaid(admin, s.getId(), "UTR-9999")).code());
    }

    // ---- permission ----

    @Test
    void everyOperationAsksForTheRightPermissionAndIsRefusedWithoutIt() {
        UUID sid = UUID.randomUUID();
        Map<String, List<Runnable>> byPermission = Map.of(
                "MANAGE_REFUNDS", List.<Runnable>of(() -> svc.createRule(admin, "GLOBAL", null, BigDecimal.ONE), () -> svc.setRuleStatus(admin, sid, "INACTIVE"), () -> svc.hold(admin), () -> run(),
                        () -> svc.approve(admin, sid), () -> svc.markPaid(admin, sid, "UTR-0000"), () -> svc.voidDraft(admin, sid)),
                "VIEW_REPORTS", List.<Runnable>of(() -> svc.ruleList(admin), () -> svc.adminSettlements(admin, null, null, 0, 10), () -> svc.adminOne(admin, sid), () -> svc.adminCommissions(admin, null, null, 0, 10),
                        () -> svc.adminPayouts(admin, 0, 10), () -> svc.platformReport(admin)),
                "VIEW_OWN_SETTLEMENTS", List.<Runnable>of(() -> svc.sellerSummary(admin), () -> svc.sellerCommissions(admin, 0, 10), () -> svc.sellerSettlements(admin, 0, 10), () -> svc.sellerOne(admin, sid), () -> svc.sellerPayouts(admin, 0, 10)));
        for (var entry : byPermission.entrySet()) {
            granted.clear(); granted.addAll(Set.of("VIEW_REPORTS", "MANAGE_REFUNDS", "VIEW_OWN_SETTLEMENTS")); granted.remove(entry.getKey());
            for (Runnable call : entry.getValue()) {
                asked.clear();
                ApiException e = fails(call);
                assertEquals(HttpStatus.FORBIDDEN, e.status());
                assertEquals("PERMISSION_DENIED", e.code());
                assertEquals(entry.getKey(), asked.get(0), "the first thing every operation does is ask for " + entry.getKey());
            }
        }
        assertEquals(0, settlements.count() + commissions.count() + rules.count() + payouts.count());
        verifyNoInteractions(orders, returns);
    }

    @Test
    void aMissingAuthorizationAnswerFailsClosed() {
        when(authz.post(anyString(), any(), eq(SettlementService.Decision.class))).thenReturn(null);
        assertEquals("PERMISSION_DENIED", fails(() -> run()).code());
    }

    // ---- reads ----

    @Test
    void adminListsFilterAndClampPaging() {
        for (int i = 0; i < 3; i++) { deliver("seller-list-" + i, "100.00"); }
        run();
        Settlement s = svc.adminSettlements(admin, "seller-list-0", null, 0, 10).items().get(0);
        svc.approve(admin, s.getId());
        assertEquals(3, svc.adminSettlements(admin, null, null, 0, 10).total());
        assertEquals(1, svc.adminSettlements(admin, "seller-list-0", "APPROVED", 0, 10).total());
        assertEquals(2, svc.adminSettlements(admin, null, "DRAFT", 0, 10).total());
        assertEquals(3, svc.adminCommissions(admin, null, null, 0, 10).total());
        assertEquals(1, svc.adminCommissions(admin, "seller-list-1", null, 0, 10).total());
        assertEquals(1, svc.adminCommissions(admin, null, "SETTLED", 0, 10).total());
        assertEquals(1, svc.adminPayouts(admin, 0, 10).total());
        assertEquals(1, svc.adminSettlements(admin, null, null, 0, 0).size(), "size 0 is raised to 1");
        assertEquals(100, svc.adminSettlements(admin, null, null, 0, 100000).size(), "size is capped at 100");
        assertEquals(0, svc.adminSettlements(admin, null, null, -4, 10).page(), "a negative page is page 0");
        assertEquals(0, svc.adminSettlements(admin, null, null, 50, 10).items().size());
        assertEquals(s.getId(), svc.adminOne(admin, s.getId()).settlement().getId());
    }

    @Test
    void thePlatformReportAddsUpWhatTheSettlementsSay() {
        UUID item = deliver("sellerRep", "1000.00");
        refund(item, "200.00");
        deliver("sellerRep2", "500.00");
        SettlementService.RunResult r = run();
        Settlement s = r.settlements().stream().filter(x -> x.getSellerId().equals("sellerRep")).findFirst().orElseThrow();
        svc.approve(admin, s.getId());
        svc.markPaid(admin, s.getId(), "UTR-REP-1");
        Map<String, Object> report = svc.platformReport(admin);
        eq2("130.00", (BigDecimal) report.get("commissionEarned"));   // 80 + 50
        eq2("1500.00", (BigDecimal) report.get("grossDelivered"));
        eq2("200.00", (BigDecimal) report.get("refundsApplied"));
        eq2("450.00", (BigDecimal) report.get("payablePending"));     // the second seller's draft
        eq2("720.00", (BigDecimal) report.get("paidOut"));
        @SuppressWarnings("unchecked") Map<String, Long> by = (Map<String, Long>) report.get("settlementsByStatus");
        assertEquals(List.of("draft", "approved", "paid", "void"), List.copyOf(by.keySet()));
        assertEquals(1L, by.get("draft"));
        assertEquals(1L, by.get("paid"));
        assertEquals(2, ((List<?>) report.get("bySeller")).size());
    }

    @Test
    void theReportOfAnEmptyPlatformIsAllZeros() {
        Map<String, Object> report = svc.platformReport(admin);
        for (String k : List.of("commissionEarned", "grossDelivered", "refundsApplied", "payablePending", "paidOut")) eq2("0.00", (BigDecimal) report.get(k));
        assertTrue(((List<?>) report.get("bySeller")).isEmpty());
    }

    // ---- seller view ----

    private AuthUser sellerUser(UUID sellerId) {
        AuthUser u = new AuthUser(UUID.randomUUID(), "SELLER", List.of("SELLER"));
        when(seller.get(eq("/api/internal/seller/by-user/" + u.userId()), eq(SettlementService.SellerRef.class))).thenReturn(new SettlementService.SellerRef(sellerId));
        return u;
    }

    @Test
    void aSellerSeesOnlyTheirOwnSettlementsCommissionsAndPayouts() {
        UUID mine = UUID.randomUUID(), theirs = UUID.randomUUID();
        deliver(mine.toString(), "100.00");
        deliver(theirs.toString(), "700.00");
        run();
        for (Settlement s : settlements.findAll()) svc.approve(admin, s.getId());
        AuthUser me = sellerUser(mine);
        assertEquals(1, svc.sellerSettlements(me, 0, 10).total());
        assertEquals(mine.toString(), svc.sellerSettlements(me, 0, 10).items().get(0).getSellerId());
        assertEquals(1, svc.sellerCommissions(me, 0, 10).total());
        assertEquals(1, svc.sellerPayouts(me, 0, 10).total());
        eq2("90.00", svc.sellerPayouts(me, 0, 10).items().get(0).getAmount());
    }

    @Test
    void aSellerCannotOpenAnotherSellersSettlement() {
        UUID mine = UUID.randomUUID(), theirs = UUID.randomUUID();
        deliver(theirs.toString(), "700.00");
        Settlement others = only(run());
        AuthUser me = sellerUser(mine);
        ApiException e = fails(() -> svc.sellerOne(me, others.getId()));
        assertEquals(HttpStatus.NOT_FOUND, e.status());
        assertEquals("SETTLEMENT_NOT_FOUND", e.code());
        assertEquals(others.getId(), svc.sellerOne(sellerUser(theirs), others.getId()).settlement().getId());
    }

    @Test
    void theSellerSummaryReflectsEarningsRefundsAndPayouts() {
        UUID sid = UUID.randomUUID();
        UUID item = deliver(sid.toString(), "1000.00");
        refund(item, "200.00");
        Settlement s = only(run());
        AuthUser me = sellerUser(sid);
        Map<String, Object> afterRun = svc.sellerSummary(me);
        eq2("10.00", (BigDecimal) afterRun.get("rate"));
        eq2("1000.00", (BigDecimal) afterRun.get("grossDelivered"));
        eq2("80.00", (BigDecimal) afterRun.get("commissionPaid"));
        eq2("200.00", (BigDecimal) afterRun.get("refunds"));
        eq2("0.00", (BigDecimal) afterRun.get("earnedNotSettled"));
        eq2("720.00", (BigDecimal) afterRun.get("awaitingPayout"));
        eq2("0.00", (BigDecimal) afterRun.get("paidOut"));
        svc.approve(admin, s.getId());
        svc.markPaid(admin, s.getId(), "UTR-SUM-1");
        Map<String, Object> afterPay = svc.sellerSummary(me);
        eq2("0.00", (BigDecimal) afterPay.get("awaitingPayout"));
        eq2("720.00", (BigDecimal) afterPay.get("paidOut"));
    }

    @Test
    void earningsNotYetSettledAreVisibleAfterADraftIsVoided() {
        UUID sid = UUID.randomUUID();
        UUID item = deliver(sid.toString(), "1000.00");
        refund(item, "200.00");
        Settlement s = only(run());
        svc.voidDraft(admin, s.getId());
        eq2("720.00", (BigDecimal) svc.sellerSummary(sellerUser(sid)).get("earnedNotSettled"));
    }

    @Test
    void aSellerWhoseAccountCannotBeResolvedGetsNothing() {
        AuthUser stranger = new AuthUser(UUID.randomUUID(), "SELLER", List.of("SELLER"));
        when(seller.get(anyString(), eq(SettlementService.SellerRef.class))).thenThrow(ApiException.notFound("SELLER_NOT_FOUND", "No seller profile"));
        assertEquals("SELLER_NOT_FOUND", fails(() -> svc.sellerSummary(stranger)).code());
        assertEquals("SELLER_NOT_FOUND", fails(() -> svc.sellerSettlements(stranger, 0, 10)).code());
    }

    @Test
    void moneyHelperRoundsHalfUpToTwoDecimals() {
        assertEquals(new BigDecimal("0.01"), SettlementService.money(new BigDecimal("0.005")));
        assertEquals(new BigDecimal("0.00"), SettlementService.money(new BigDecimal("0.0049")));
        assertEquals(new BigDecimal("100.00"), SettlementService.money(new BigDecimal("99.995")));
        assertEquals(new BigDecimal("-0.01"), SettlementService.money(new BigDecimal("-0.005")));
        assertEquals(new BigDecimal("5.00"), SettlementService.money(new BigDecimal("5")));
    }
}
