package com.shop.payment.domain.repo;

import com.shop.payment.domain.Entities.Refund;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RefundRepository extends JpaRepository<Refund, java.util.UUID> {
    java.util.Optional<Refund> findByRefundRef(String ref);
    java.util.List<Refund> findByPaymentIdOrderByCreatedAtAsc(java.util.UUID paymentId);
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(r.amount),0) from PaymentRefund r where r.paymentId = :pid and r.status <> 'FAILED'")
    java.math.BigDecimal refundedFor(@org.springframework.data.repository.query.Param("pid") java.util.UUID pid);
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(r.amount),0) from PaymentRefund r where r.status = 'COMPLETED'")
    java.math.BigDecimal totalRefunded();
    org.springframework.data.domain.Page<Refund> findAllByOrderByCreatedAtDesc(org.springframework.data.domain.Pageable p);
}
