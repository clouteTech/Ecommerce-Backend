package com.shop.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.payment.config.AppProps;
import com.shop.payment.domain.Entities.*;
import com.shop.payment.domain.repo.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentServiceTest {
    static final String WEBHOOK_SECRET = "webhook-test-secret";
    @Mock PaymentRepository payments; @Mock TxnRepository txns; @Mock RefundRepository refunds; @Mock InternalClient authz, orders; @Mock JdbcTemplate jdbc; @Mock TransactionTemplate tx;
    final ObjectMapper json = new ObjectMapper();
    final AuthUser customer = new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
    PaymentService svc;

    @SuppressWarnings("unchecked")
    @BeforeEach void setUp() {
        svc = new PaymentService(payments, txns, refunds, authz, orders, new AppProps("s", 900, "k", "a", "o", "LOCAL_TEST", WEBHOOK_SECRET, 3), json, jdbc, tx);
        doAnswer(i -> { ((Consumer<TransactionStatus>) i.getArgument(0)).accept(null); return null; }).when(tx).executeWithoutResult(any());
        when(authz.post(anyString(), any(), eq(PaymentService.Decision.class))).thenReturn(new PaymentService.Decision(true, "ok", null));
        when(payments.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0)); when(payments.save(any())).thenAnswer(i -> i.getArgument(0)); when(refunds.save(any())).thenAnswer(i -> i.getArgument(0));
        when(refunds.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
    }

    private JsonNode orderView(UUID owner, String method, String status, String total) { try { return json.readTree("{\"order\":{\"userId\":\"" + owner + "\",\"paymentMethod\":\"" + method + "\",\"status\":\"" + status + "\",\"total\":" + total + "}}"); } catch (Exception e) { throw new RuntimeException(e); } }
    private Payment payment(UUID orderId, String status, String amount, int attempt) { Payment p = new Payment(); p.setId(UUID.randomUUID()); p.setOrderId(orderId); p.setUserId(customer.userId()); p.setAmount(new BigDecimal(amount)); p.setStatus(status); p.setProvider("LOCAL_TEST"); p.setAttemptNo(attempt); return p; }
    private String event(String eventId, UUID paymentId, String status, String amount) { return "{\"eventId\":\"" + eventId + "\",\"paymentId\":\"" + paymentId + "\",\"status\":\"" + status + "\"" + (amount == null ? "" : ",\"amount\":" + amount) + "}"; }
    private ApiException api(Runnable r) { return catchThrowableOfType(ApiException.class, r::run); }
    private void orderIs(UUID owner, String method, String status, String total) { when(orders.get(anyString(), eq(JsonNode.class))).thenReturn(orderView(owner, method, status, total)); }

    // ---------- initiate ----------
    @Test void initiateCreatesFirstAttemptForTheOrderTotal() {
        UUID oid = UUID.randomUUID(); orderIs(customer.userId(), "ONLINE", "PENDING_PAYMENT", "118.50"); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of());
        PaymentService.Initiated r = svc.initiate(customer, oid);
        assertThat(r.amount()).isEqualByComparingTo("118.50"); assertThat(r.attempt()).isEqualTo(1); assertThat(r.simulator()).isTrue(); assertThat(r.status()).isEqualTo("INITIATED"); assertThat(r.currency()).isEqualTo("INR");
        verify(orders, never()).post(contains("payment-retry"), any(), any());
    }
    @Test void initiateRequiresPlaceOrderPermission() {
        when(authz.post(anyString(), any(), eq(PaymentService.Decision.class))).thenReturn(new PaymentService.Decision(false, "NOT_GRANTED", null));
        assertThat(api(() -> svc.initiate(customer, UUID.randomUUID())).code()).isEqualTo("PERMISSION_DENIED"); verifyNoInteractions(orders, payments);
    }
    @Test void initiateForSomeoneElsesOrderLooksLikeNotFound() {
        orderIs(UUID.randomUUID(), "ONLINE", "PENDING_PAYMENT", "10");
        ApiException e = api(() -> svc.initiate(customer, UUID.randomUUID())); assertThat(e.status().value()).isEqualTo(404); assertThat(e.code()).isEqualTo("ORDER_NOT_FOUND");
    }
    @Test void initiateRefusesCodOrdersAndNonPayableStates() {
        UUID oid = UUID.randomUUID();
        orderIs(customer.userId(), "COD", "PENDING_PAYMENT", "10"); assertThat(api(() -> svc.initiate(customer, oid)).code()).isEqualTo("NOT_ONLINE");
        for (String st : List.of("CONFIRMED", "CANCELLED", "DELIVERED")) { orderIs(customer.userId(), "ONLINE", st, "10"); assertThat(api(() -> svc.initiate(customer, oid)).code()).as(st).isEqualTo("NOT_PAYABLE"); }
    }
    @Test void initiateRefusesAlreadyPaidOrder() {
        UUID oid = UUID.randomUUID(); orderIs(customer.userId(), "ONLINE", "PENDING_PAYMENT", "10"); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(payment(oid, "SUCCESS", "10", 1)));
        assertThat(api(() -> svc.initiate(customer, oid)).code()).isEqualTo("ALREADY_PAID");
    }
    @Test void doubleClickReturnsTheSameOpenAttempt() {
        UUID oid = UUID.randomUUID(); Payment open = payment(oid, "INITIATED", "10", 1); orderIs(customer.userId(), "ONLINE", "PENDING_PAYMENT", "10"); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(open));
        assertThat(svc.initiate(customer, oid).paymentId()).isEqualTo(open.getId()); verify(payments, never()).saveAndFlush(any());
    }
    @Test void retryAfterFailureCreatesNextAttemptAndTellsTheOrder() {
        UUID oid = UUID.randomUUID(); orderIs(customer.userId(), "ONLINE", "PENDING_PAYMENT", "10"); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(payment(oid, "FAILED", "10", 1)));
        assertThat(svc.initiate(customer, oid).attempt()).isEqualTo(2); verify(orders).post(eq("/api/internal/orders/" + oid + "/payment-retry"), any(), any());
    }
    @Test void retryStillWorksWhenOrderNotificationFails() {
        UUID oid = UUID.randomUUID(); orderIs(customer.userId(), "ONLINE", "PENDING_PAYMENT", "10"); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(payment(oid, "FAILED", "10", 1)));
        when(orders.post(contains("payment-retry"), any(), any())).thenThrow(new RuntimeException("down")); assertThat(svc.initiate(customer, oid).attempt()).isEqualTo(2);
    }
    @Test void attemptsAreCappedAtConfiguredMaximum() {
        UUID oid = UUID.randomUUID(); orderIs(customer.userId(), "ONLINE", "PENDING_PAYMENT", "10");
        when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(payment(oid, "FAILED", "10", 1), payment(oid, "FAILED", "10", 2), payment(oid, "FAILED", "10", 3)));
        assertThat(api(() -> svc.initiate(customer, oid)).code()).isEqualTo("TOO_MANY_ATTEMPTS");
    }
    @Test void concurrentInitiationLosingTheRaceIsAConflictNotAServerError() {
        UUID oid = UUID.randomUUID(); orderIs(customer.userId(), "ONLINE", "PENDING_PAYMENT", "10"); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of());
        when(payments.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_open_payment"));
        assertThat(api(() -> svc.initiate(customer, oid)).code()).isEqualTo("PAYMENT_CONFLICT");
    }

    // ---------- webhook ----------
    @Test void webhookRejectsMissingOrWrongSignature() {
        String body = event("e1", UUID.randomUUID(), "SUCCESS", null);
        assertThat(api(() -> svc.webhook(body, null)).code()).isEqualTo("BAD_SIGNATURE");
        assertThat(api(() -> svc.webhook(body, "deadbeef")).code()).isEqualTo("BAD_SIGNATURE");
        assertThat(api(() -> svc.webhook(body, PaymentService.hmac("other-secret", body))).status().value()).isEqualTo(401);
        verifyNoInteractions(payments, orders);
    }
    @Test void signatureCoversTheExactBodyAnyTamperingInvalidatesIt() {
        UUID pid = UUID.randomUUID(); String body = event("e1", pid, "FAILED", null), sig = PaymentService.hmac(WEBHOOK_SECRET, body);
        assertThat(api(() -> svc.webhook(body.replace("FAILED", "SUCCESS"), sig)).code()).isEqualTo("BAD_SIGNATURE");
    }
    @Test void hmacIsDeterministicLowercaseHexSha256() {
        String s = PaymentService.hmac("k", "m"); assertThat(s).hasSize(64).matches("[0-9a-f]+").isEqualTo(PaymentService.hmac("k", "m")).isNotEqualTo(PaymentService.hmac("k2", "m"));
        assertThat(PaymentService.hmac("key", "The quick brown fox jumps over the lazy dog")).isEqualTo("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8");
    }
    private Map<String, String> signed(String body) { return svc.webhook(body, PaymentService.hmac(WEBHOOK_SECRET, body)); }
    @Test void malformedEventsAreRejectedAfterSignatureCheck() {
        for (String bad : List.of("not json", "{}", "{\"eventId\":\"e\",\"paymentId\":\"nope\",\"status\":\"SUCCESS\"}", event("", UUID.randomUUID(), "SUCCESS", null), event("e", UUID.randomUUID(), "PENDING", null)))
            assertThat(api(() -> signed(bad)).code()).as(bad).isEqualTo("MALFORMED_EVENT");
    }
    @Test void webhookForUnknownPaymentIs404() { when(payments.findById(any())).thenReturn(Optional.empty()); assertThat(api(() -> signed(event("e", UUID.randomUUID(), "SUCCESS", null))).status().value()).isEqualTo(404); }
    @Test void successWithWrongAmountIsRejectedAndNothingIsRecorded() {
        Payment p = payment(UUID.randomUUID(), "INITIATED", "100.00", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p));
        assertThat(api(() -> signed(event("e", p.getId(), "SUCCESS", "99.99"))).code()).isEqualTo("AMOUNT_MISMATCH"); verify(txns, never()).saveAndFlush(any()); verifyNoInteractions(orders); assertThat(p.getStatus()).isEqualTo("INITIATED");
    }
    @Test void amountComparisonIgnoresScale() {
        Payment p = payment(UUID.randomUUID(), "INITIATED", "100.00", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId("e")).thenReturn(Optional.empty());
        assertThat(signed(event("e", p.getId(), "SUCCESS", "100")).get("status")).isEqualTo("PROCESSED"); assertThat(p.getStatus()).isEqualTo("SUCCESS");
    }
    @Test void successMarksPaymentRecordsTxnWritesOutboxAndNotifiesOrder() {
        Payment p = payment(UUID.randomUUID(), "INITIATED", "100.00", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId("e1")).thenReturn(Optional.empty());
        Map<String, String> r = signed(event("e1", p.getId(), "SUCCESS", "100.00"));
        assertThat(r.get("status")).isEqualTo("PROCESSED"); assertThat(p.getStatus()).isEqualTo("SUCCESS"); assertThat(p.getFailureReason()).isNull();
        ArgumentCaptor<Txn> t = ArgumentCaptor.forClass(Txn.class); verify(txns).saveAndFlush(t.capture()); assertThat(t.getValue().getProviderTxnId()).isEqualTo("e1"); assertThat(t.getValue().getType()).isEqualTo("CHARGE");
        verify(jdbc).update(contains("outbox_events"), eq(p.getId()), eq("PaymentCompleted"), anyString());
        verify(orders).post(eq("/api/internal/orders/" + p.getOrderId() + "/payment-result"), eq(Map.of("status", "SUCCESS", "paymentId", p.getId().toString())), any());
    }
    @Test void failureStoresReasonAndRaisesPaymentFailed() {
        Payment p = payment(UUID.randomUUID(), "INITIATED", "100.00", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId(any())).thenReturn(Optional.empty());
        signed("{\"eventId\":\"e2\",\"paymentId\":\"" + p.getId() + "\",\"status\":\"FAILED\",\"reason\":\"Card declined\"}");
        assertThat(p.getStatus()).isEqualTo("FAILED"); assertThat(p.getFailureReason()).isEqualTo("Card declined"); verify(jdbc).update(contains("outbox_events"), eq(p.getId()), eq("PaymentFailed"), anyString());
    }
    @Test void duplicateEventIsNotProcessedTwiceButOrderIsReNotified() {
        Payment p = payment(UUID.randomUUID(), "SUCCESS", "100.00", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId("dup")).thenReturn(Optional.of(new Txn()));
        assertThat(signed(event("dup", p.getId(), "SUCCESS", "100.00")).get("status")).isEqualTo("DUPLICATE"); verify(txns, never()).saveAndFlush(any()); verify(jdbc, never()).update(anyString(), any(), any(), any()); verify(orders).post(contains("payment-result"), any(), any());
    }
    @Test void lateFailureEventCannotOverwriteASettledPayment() {
        Payment p = payment(UUID.randomUUID(), "SUCCESS", "100.00", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId(any())).thenReturn(Optional.empty());
        signed(event("late", p.getId(), "FAILED", null)); assertThat(p.getStatus()).isEqualTo("SUCCESS"); verify(jdbc, never()).update(anyString(), any(), any(), any());
    }
    @Test void raceOnDuplicateEventIdIsSwallowed() {
        Payment p = payment(UUID.randomUUID(), "INITIATED", "100.00", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId(any())).thenReturn(Optional.empty());
        when(txns.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_provider_txn"));
        assertThatCode(() -> signed(event("race", p.getId(), "SUCCESS", "100.00"))).doesNotThrowAnyException();
    }
    @Test void downstreamOrderFailureSurfacesSoTheProviderRetries() {
        Payment p = payment(UUID.randomUUID(), "INITIATED", "100.00", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId(any())).thenReturn(Optional.empty());
        when(orders.post(anyString(), any(), any())).thenThrow(new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "down"));
        assertThat(api(() -> signed(event("e9", p.getId(), "SUCCESS", "100.00"))).status().value()).isEqualTo(503);
    }

    // ---------- simulate ----------
    @Test void simulateRunsTheRealWebhookPathAndReturnsUpdatedPayment() {
        Payment p = payment(UUID.randomUUID(), "INITIATED", "50.00", 1); when(payments.findByIdAndUserId(p.getId(), customer.userId())).thenReturn(Optional.of(p)); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId(any())).thenReturn(Optional.empty());
        assertThat(svc.simulate(customer, p.getId(), "SUCCESS").status()).isEqualTo("SUCCESS"); verify(orders).post(contains("payment-result"), any(), any());
    }
    @Test void simulateFailureOutcomeMarksFailed() {
        Payment p = payment(UUID.randomUUID(), "INITIATED", "50.00", 1); when(payments.findByIdAndUserId(p.getId(), customer.userId())).thenReturn(Optional.of(p)); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); when(txns.findByProviderTxnId(any())).thenReturn(Optional.empty());
        assertThat(svc.simulate(customer, p.getId(), "FAILURE").status()).isEqualTo("FAILED"); assertThat(p.getFailureReason()).contains("simulated");
    }
    @Test void simulateOtherUsersPaymentSettledPaymentAndRealProviderAreRefused() {
        assertThat(api(() -> svc.simulate(customer, UUID.randomUUID(), "SUCCESS")).code()).isEqualTo("PAYMENT_NOT_FOUND");
        Payment done = payment(UUID.randomUUID(), "SUCCESS", "5", 1); when(payments.findByIdAndUserId(done.getId(), customer.userId())).thenReturn(Optional.of(done)); assertThat(api(() -> svc.simulate(customer, done.getId(), "SUCCESS")).code()).isEqualTo("ALREADY_SETTLED");
        Payment real = payment(UUID.randomUUID(), "INITIATED", "5", 1); real.setProvider("RAZORPAY"); when(payments.findByIdAndUserId(real.getId(), customer.userId())).thenReturn(Optional.of(real)); assertThat(api(() -> svc.simulate(customer, real.getId(), "SUCCESS")).code()).isEqualTo("NOT_SIMULATED");
    }

    // ---------- refunds ----------
    private Payment paid(UUID oid, String amount) { Payment p = payment(oid, "SUCCESS", amount, 1); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(p)); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); return p; }
    @Test void refundWithoutCompletedPaymentIsConflict() { UUID oid = UUID.randomUUID(); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(payment(oid, "FAILED", "10", 1))); assertThat(api(() -> svc.refund(oid, BigDecimal.ONE, "r", null, null)).code()).isEqualTo("NOT_PAID"); }
    @Test void fullRefundCompletesAndMarksPaymentRefunded() {
        UUID oid = UUID.randomUUID(); Payment p = paid(oid, "100.00"); when(refunds.findByRefundRef(any())).thenReturn(Optional.empty()); when(refunds.refundedFor(p.getId())).thenReturn(BigDecimal.ZERO);
        Refund r = svc.refund(oid, new BigDecimal("100"), "damaged", null, null);
        assertThat(r.getStatus()).isEqualTo("COMPLETED"); assertThat(r.getAmount()).isEqualByComparingTo("100.00"); assertThat(r.getRefundRef()).isEqualTo("ORDER-" + oid); assertThat(p.getStatus()).isEqualTo("REFUNDED"); assertThat(r.getProcessedAt()).isNotNull();
        verify(jdbc).update(contains("outbox_events"), eq(r.getId()), eq("RefundCompleted"), anyString());
    }
    @Test void partialRefundLeavesPaymentPartiallyRefundedAndSecondRefundCompletesIt() {
        UUID oid = UUID.randomUUID(); Payment p = paid(oid, "100.00"); when(refunds.findByRefundRef(any())).thenReturn(Optional.empty());
        when(refunds.refundedFor(p.getId())).thenReturn(BigDecimal.ZERO); svc.refund(oid, new BigDecimal("40"), "r", UUID.randomUUID(), "RET-1"); assertThat(p.getStatus()).isEqualTo("PARTIALLY_REFUNDED");
        when(refunds.refundedFor(p.getId())).thenReturn(new BigDecimal("40.00")); svc.refund(oid, new BigDecimal("60"), "r", null, "RET-2"); assertThat(p.getStatus()).isEqualTo("REFUNDED");
    }
    @Test void refundCannotExceedWhatWasPaid() {
        UUID oid = UUID.randomUUID(); Payment p = paid(oid, "100.00"); when(refunds.findByRefundRef(any())).thenReturn(Optional.empty()); when(refunds.refundedFor(p.getId())).thenReturn(new BigDecimal("99.99"));
        ApiException e = api(() -> svc.refund(oid, new BigDecimal("0.02"), "r", null, "X")); assertThat(e.code()).isEqualTo("REFUND_EXCEEDS_PAYMENT"); assertThat(e.getMessage()).contains("100.00").contains("99.99"); verify(refunds, never()).saveAndFlush(any());
    }
    @Test void refundUpToExactRemainingBalanceIsAllowed() { UUID oid = UUID.randomUUID(); Payment p = paid(oid, "100.00"); when(refunds.findByRefundRef(any())).thenReturn(Optional.empty()); when(refunds.refundedFor(p.getId())).thenReturn(new BigDecimal("99.99")); assertThat(svc.refund(oid, new BigDecimal("0.01"), "r", null, "X").getStatus()).isEqualTo("COMPLETED"); }
    @Test void refundIsIdempotentPerRefundRef() {
        UUID oid = UUID.randomUUID(); paid(oid, "100.00"); Refund existing = new Refund(); existing.setId(UUID.randomUUID()); when(refunds.findByRefundRef("RET-9")).thenReturn(Optional.of(existing));
        assertThat(svc.refund(oid, new BigDecimal("10"), "r", null, "RET-9")).isSameAs(existing); verify(refunds, never()).saveAndFlush(any());
    }
    @Test void blankRefundRefFallsBackToOrderBasedKey() { UUID oid = UUID.randomUUID(); paid(oid, "10"); Refund existing = new Refund(); when(refunds.findByRefundRef("ORDER-" + oid)).thenReturn(Optional.of(existing)); assertThat(svc.refund(oid, BigDecimal.ONE, "r", null, "  ")).isSameAs(existing); }
    @Test void concurrentDuplicateRefundReturnsTheWinner() {
        UUID oid = UUID.randomUUID(); Payment p = paid(oid, "100"); Refund winner = new Refund(); when(refunds.findByRefundRef("R")).thenReturn(Optional.empty(), Optional.of(winner)); when(refunds.refundedFor(p.getId())).thenReturn(BigDecimal.ZERO);
        when(refunds.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_refund_ref")); assertThat(svc.refund(oid, BigDecimal.TEN, "r", null, "R")).isSameAs(winner);
    }
    @Test void longRefundReasonIsTruncatedInTheTransactionNote() {
        UUID oid = UUID.randomUUID(); Payment p = paid(oid, "100"); when(refunds.findByRefundRef(any())).thenReturn(Optional.empty()); when(refunds.refundedFor(p.getId())).thenReturn(BigDecimal.ZERO);
        svc.refund(oid, BigDecimal.TEN, "x".repeat(300), null, "L"); ArgumentCaptor<Txn> t = ArgumentCaptor.forClass(Txn.class); verify(txns).save(t.capture()); assertThat(t.getValue().getNote()).hasSize(200); assertThat(t.getValue().getType()).isEqualTo("REFUND");
    }

    // ---------- COD ----------
    @Test void codCollectionCreatesSuccessfulCodPaymentOnce() {
        UUID oid = UUID.randomUUID(); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of());
        Payment p = svc.codCollected(oid, customer.userId(), new BigDecimal("75.00")); assertThat(p.getMethod()).isEqualTo("COD"); assertThat(p.getStatus()).isEqualTo("SUCCESS"); assertThat(p.getProvider()).isEqualTo("COD");
        verify(txns).save(argThat(t -> ("COD-" + oid).equals(t.getProviderTxnId())));
    }
    @Test void codCollectionIsIdempotent() { UUID oid = UUID.randomUUID(); Payment ex = payment(oid, "SUCCESS", "5", 1); ex.setMethod("COD"); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(ex)); assertThat(svc.codCollected(oid, customer.userId(), BigDecimal.TEN)).isSameAs(ex); verify(payments, never()).saveAndFlush(any()); }

    // ---------- queries ----------
    @Test void forOrderOnlyReturnsOwnPayments() { UUID oid = UUID.randomUUID(); Payment mine = payment(oid, "SUCCESS", "1", 1), other = payment(oid, "SUCCESS", "1", 2); other.setUserId(UUID.randomUUID()); when(payments.findByOrderIdOrderByAttemptNoAsc(oid)).thenReturn(List.of(mine, other)); assertThat(svc.forOrder(customer, oid)).containsExactly(mine); }
    @Test void adminListClampsPagingAndHandlesNullStatus() {
        when(payments.search(any(), any())).thenReturn(new PageImpl<>(List.of())); svc.adminList(customer, null, -3, 5000);
        ArgumentCaptor<Pageable> pc = ArgumentCaptor.forClass(Pageable.class); verify(payments).search(eq(""), pc.capture()); assertThat(pc.getValue().getPageNumber()).isZero(); assertThat(pc.getValue().getPageSize()).isEqualTo(100);
    }
    @Test void adminQueriesNeedTheRightPermissions() {
        when(authz.post(anyString(), any(), eq(PaymentService.Decision.class))).thenReturn(new PaymentService.Decision(false, "NOT_GRANTED", null));
        assertThat(api(() -> svc.adminList(customer, null, 0, 10)).status().value()).isEqualTo(403); assertThat(api(() -> svc.report(customer)).status().value()).isEqualTo(403); assertThat(api(() -> svc.adminRefunds(customer, 0, 10)).status().value()).isEqualTo(403); assertThat(api(() -> svc.adminDetail(customer, UUID.randomUUID())).status().value()).isEqualTo(403);
    }
    @Test void adminDetailAssemblesPaymentTransactionsAndRefunds() { Payment p = payment(UUID.randomUUID(), "SUCCESS", "1", 1); when(payments.findById(p.getId())).thenReturn(Optional.of(p)); Map<String, Object> d = svc.adminDetail(customer, p.getId()); assertThat(d).containsKeys("payment", "transactions", "refunds"); assertThat(api(() -> svc.adminDetail(customer, UUID.randomUUID())).status().value()).isEqualTo(404); }
    @Test void reportListsEveryStatusWithTotals() {
        when(payments.countByStatus("SUCCESS")).thenReturn(4L); when(payments.collected()).thenReturn(new BigDecimal("400")); when(refunds.totalRefunded()).thenReturn(new BigDecimal("50"));
        Map<String, Object> m = svc.report(customer); @SuppressWarnings("unchecked") Map<String, Long> by = (Map<String, Long>) m.get("byStatus");
        assertThat(by.keySet()).containsExactly("initiated", "success", "failed", "partially_refunded", "refunded"); assertThat(by.get("success")).isEqualTo(4L); assertThat(m.get("provider")).isEqualTo("LOCAL_TEST"); assertThat((BigDecimal) m.get("collected")).isEqualByComparingTo("400");
    }
}
