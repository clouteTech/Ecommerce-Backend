package com.shop.returns.domain.repo;

import com.shop.returns.domain.Entities.Ret;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReturnRepository extends JpaRepository<Ret, java.util.UUID> {
    java.util.Optional<Ret> findByIdAndUserId(java.util.UUID id, java.util.UUID userId);
    org.springframework.data.domain.Page<Ret> findByUserIdOrderByCreatedAtDesc(java.util.UUID userId, org.springframework.data.domain.Pageable p);
    org.springframework.data.domain.Page<Ret> findBySellerIdOrderByCreatedAtDesc(String sellerId, org.springframework.data.domain.Pageable p);
    java.util.List<Ret> findByOrderId(java.util.UUID orderId);
    @org.springframework.data.jpa.repository.Query("select r from ReturnRequest r where (:status = '' or r.status = :status)")
    org.springframework.data.domain.Page<Ret> search(@org.springframework.data.repository.query.Param("status") String status, org.springframework.data.domain.Pageable p);
    long countByStatus(String status);
}
