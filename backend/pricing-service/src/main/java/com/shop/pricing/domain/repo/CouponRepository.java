package com.shop.pricing.domain.repo;

import com.shop.pricing.domain.Entities.Coupon;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CouponRepository extends JpaRepository<Coupon, java.util.UUID> {
    java.util.Optional<Coupon> findByCodeIgnoreCase(String code);
    boolean existsByCodeIgnoreCase(String code);
    org.springframework.data.domain.Page<Coupon> findAllByOrderByCreatedAtDesc(org.springframework.data.domain.Pageable pageable);
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update Coupon c set c.usedCount = c.usedCount + 1 where c.id = :id and c.status = 'ACTIVE' and (c.usageLimit is null or c.usedCount < c.usageLimit)")
    int claim(@org.springframework.data.repository.query.Param("id") java.util.UUID id);
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update Coupon c set c.usedCount = c.usedCount - 1 where c.id = :id and c.usedCount > 0")
    int unclaim(@org.springframework.data.repository.query.Param("id") java.util.UUID id);
}
