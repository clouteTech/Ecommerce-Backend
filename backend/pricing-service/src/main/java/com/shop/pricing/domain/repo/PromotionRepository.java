package com.shop.pricing.domain.repo;

import com.shop.pricing.domain.Entities.Promotion;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PromotionRepository extends JpaRepository<Promotion, java.util.UUID> {
    java.util.List<Promotion> findByStatusAndStartsAtLessThanEqualAndEndsAtGreaterThan(String status, java.time.Instant a, java.time.Instant b);
    org.springframework.data.domain.Page<Promotion> findAllByOrderByCreatedAtDesc(org.springframework.data.domain.Pageable pageable);
}
