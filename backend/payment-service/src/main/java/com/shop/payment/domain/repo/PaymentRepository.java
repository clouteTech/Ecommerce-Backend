package com.shop.payment.domain.repo;

import com.shop.payment.domain.Entities.Payment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<Payment, java.util.UUID> {
    java.util.List<Payment> findByOrderIdOrderByAttemptNoAsc(java.util.UUID orderId);
    java.util.Optional<Payment> findByIdAndUserId(java.util.UUID id, java.util.UUID userId);
    @org.springframework.data.jpa.repository.Query("select p from Payment p where (:status = '' or p.status = :status)")
    org.springframework.data.domain.Page<Payment> search(@org.springframework.data.repository.query.Param("status") String status, org.springframework.data.domain.Pageable pageable);
    long countByStatus(String status);
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(p.amount),0) from Payment p where p.status in ('SUCCESS','PARTIALLY_REFUNDED','REFUNDED')")
    java.math.BigDecimal collected();
}
