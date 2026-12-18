package com.shop.payment.repo;

import com.shop.payment.domain.Entities.*;
import com.shop.payment.domain.repo.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"})
class PaymentRepositoryTest {
    @Autowired PaymentRepository payments; @Autowired TxnRepository txns; @Autowired RefundRepository refunds;

    private Payment pay(UUID order, UUID user, String status, String amount, int attempt) { Payment p = new Payment(); p.setId(UUID.randomUUID()); p.setOrderId(order); p.setUserId(user); p.setStatus(status); p.setAmount(new BigDecimal(amount)); p.setProvider("LOCAL_TEST"); p.setAttemptNo(attempt); return payments.saveAndFlush(p); }
    private Refund refund(UUID payment, String amount, String ref, String status) { Refund r = new Refund(); r.setId(UUID.randomUUID()); r.setPaymentId(payment); r.setAmount(new BigDecimal(amount)); r.setRefundRef(ref); r.setStatus(status); r.setReason("r"); return refunds.saveAndFlush(r); }

    @Test void attemptsComeBackInOrder() { UUID o = UUID.randomUUID(), u = UUID.randomUUID(); pay(o, u, "FAILED", "1", 2); pay(o, u, "FAILED", "1", 1); pay(UUID.randomUUID(), u, "FAILED", "1", 1); assertThat(payments.findByOrderIdOrderByAttemptNoAsc(o)).extracting(Payment::getAttemptNo).containsExactly(1, 2); }
    @Test void paymentLookupIsScopedToOwner() { UUID u = UUID.randomUUID(); Payment p = pay(UUID.randomUUID(), u, "INITIATED", "1", 1); assertThat(payments.findByIdAndUserId(p.getId(), u)).isPresent(); assertThat(payments.findByIdAndUserId(p.getId(), UUID.randomUUID())).isEmpty(); }
    @Test void defaultsAndTimestamps() { Payment p = pay(UUID.randomUUID(), UUID.randomUUID(), "INITIATED", "1", 1); assertThat(p.getCurrency()).isEqualTo("INR"); assertThat(p.getMethod()).isEqualTo("ONLINE"); assertThat(p.getCreatedAt()).isNotNull(); }
    @Test void searchByStatusEmptyMeansAllAndPaginates() {
        UUID u = UUID.randomUUID(); for (int i = 0; i < 5; i++) pay(UUID.randomUUID(), u, i < 2 ? "SUCCESS" : "FAILED", "1", 1);
        assertThat(payments.search("", PageRequest.of(0, 3)).getTotalElements()).isEqualTo(5); assertThat(payments.search("", PageRequest.of(0, 3)).getContent()).hasSize(3);
        assertThat(payments.search("SUCCESS", PageRequest.of(0, 10)).getTotalElements()).isEqualTo(2); assertThat(payments.search("REFUNDED", PageRequest.of(0, 10)).getContent()).isEmpty();
    }
    @Test void countAndCollectedSums() { UUID u = UUID.randomUUID(); pay(UUID.randomUUID(), u, "SUCCESS", "10.50", 1); pay(UUID.randomUUID(), u, "SUCCESS", "4.50", 1); pay(UUID.randomUUID(), u, "FAILED", "99", 1); assertThat(payments.countByStatus("SUCCESS")).isEqualTo(2); assertThat(payments.collected()).isEqualByComparingTo("15.00"); }
    @Test void collectedIsZeroWithNoPayments() { assertThat(payments.collected()).isEqualByComparingTo("0"); }
    @Test void transactionsAreFoundByProviderIdAndPayment() {
        UUID pid = UUID.randomUUID(); Txn t = new Txn(); t.setId(UUID.randomUUID()); t.setPaymentId(pid); t.setType("CHARGE"); t.setStatus("SUCCESS"); t.setProviderTxnId("evt-1"); t.setAmount(BigDecimal.TEN); txns.saveAndFlush(t);
        assertThat(txns.findByProviderTxnId("evt-1")).isPresent(); assertThat(txns.findByProviderTxnId("nope")).isEmpty(); assertThat(txns.findByPaymentIdOrderByCreatedAtAsc(pid)).hasSize(1);
    }
    @Test void refundedForCountsInFlightAndCompletedRefundsButNotFailedOnes() {
        UUID p1 = UUID.randomUUID(), p2 = UUID.randomUUID(); refund(p1, "10.00", "A", "COMPLETED"); refund(p1, "5.25", "B", "COMPLETED"); refund(p1, "20", "C", "PROCESSING"); refund(p1, "99", "F", "FAILED"); refund(p2, "7", "D", "COMPLETED");
        assertThat(refunds.refundedFor(p1)).isEqualByComparingTo("35.25"); assertThat(refunds.refundedFor(UUID.randomUUID())).isEqualByComparingTo("0");
    }
    @Test void totalRefundedSumsOnlyCompletedRefunds() {
        UUID p1 = UUID.randomUUID(); refund(p1, "10.00", "A", "COMPLETED"); refund(p1, "5.25", "B", "COMPLETED"); refund(p1, "20", "C", "PROCESSING"); refund(p1, "99", "F", "FAILED");
        assertThat(refunds.totalRefunded()).isEqualByComparingTo("15.25");
    }
    @Test void refundLookupByRefAndNewestFirstListing() throws Exception {
        UUID p = UUID.randomUUID(); refund(p, "1", "R1", "COMPLETED"); Thread.sleep(5); refund(p, "2", "R2", "COMPLETED");
        assertThat(refunds.findByRefundRef("R1")).isPresent(); assertThat(refunds.findByRefundRef("zzz")).isEmpty();
        assertThat(refunds.findAllByOrderByCreatedAtDesc(PageRequest.of(0, 10)).getContent()).extracting(Refund::getRefundRef).containsExactly("R2", "R1"); assertThat(refunds.findByPaymentIdOrderByCreatedAtAsc(p)).extracting(Refund::getRefundRef).containsExactly("R1", "R2");
    }
}
