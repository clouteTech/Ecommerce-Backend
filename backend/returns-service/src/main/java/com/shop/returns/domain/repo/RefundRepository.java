package com.shop.returns.domain.repo;

import com.shop.returns.domain.Entities.Refund;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RefundRepository extends JpaRepository<Refund, java.util.UUID> {
    java.util.Optional<Refund> findByReturnId(java.util.UUID returnId);
    org.springframework.data.domain.Page<Refund> findAllByOrderByCreatedAtDesc(org.springframework.data.domain.Pageable p);
    java.util.List<Refund> findByStatusAndProcessedAtBetween(String status, java.time.Instant from, java.time.Instant to);
    long countByStatus(String status);
}
