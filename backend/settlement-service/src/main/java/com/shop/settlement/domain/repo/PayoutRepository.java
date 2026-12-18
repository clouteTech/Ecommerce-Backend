package com.shop.settlement.domain.repo;

import com.shop.settlement.domain.Entities.Payout;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PayoutRepository extends JpaRepository<Payout, java.util.UUID> {
    java.util.Optional<Payout> findBySettlementId(java.util.UUID id);
    org.springframework.data.domain.Page<Payout> findBySellerIdOrderByCreatedAtDesc(String sellerId, org.springframework.data.domain.Pageable p);
    org.springframework.data.domain.Page<Payout> findAllByOrderByCreatedAtDesc(org.springframework.data.domain.Pageable p);
}
