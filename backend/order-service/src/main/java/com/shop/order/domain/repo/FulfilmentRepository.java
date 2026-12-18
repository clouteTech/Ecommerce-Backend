package com.shop.order.domain.repo;

import com.shop.order.domain.Entities.Fulfilment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FulfilmentRepository extends JpaRepository<Fulfilment, java.util.UUID> {
    java.util.List<Fulfilment> findByOrderId(java.util.UUID orderId);
    org.springframework.data.domain.Page<Fulfilment> findBySellerIdOrderByCreatedAtDesc(String sellerId, org.springframework.data.domain.Pageable p);
    org.springframework.data.domain.Page<Fulfilment> findBySellerIdAndStatusOrderByCreatedAtDesc(String sellerId, String status, org.springframework.data.domain.Pageable p);
    java.util.List<Fulfilment> findByStatusAndUpdatedAtGreaterThanEqualAndUpdatedAtLessThan(String status, java.time.Instant from, java.time.Instant to);
    long countBySellerIdAndStatus(String sellerId, String status);
}
