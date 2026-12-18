package com.shop.seller.domain.repo;

import com.shop.seller.domain.Entities.StatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StatusHistoryRepository extends JpaRepository<StatusHistory, java.util.UUID> {
    java.util.List<StatusHistory> findBySellerIdOrderByCreatedAtDesc(java.util.UUID sellerId);
}
