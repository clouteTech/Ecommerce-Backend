package com.shop.pricing.domain.repo;

import com.shop.pricing.domain.Entities.Redemption;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RedemptionRepository extends JpaRepository<Redemption, java.util.UUID> {
    java.util.Optional<Redemption> findByCouponIdAndOrderRef(java.util.UUID couponId, String orderRef);
    java.util.List<Redemption> findByOrderRef(String orderRef);
    long countByCouponIdAndUserIdAndStatus(java.util.UUID couponId, java.util.UUID userId, String status);
    long countByCouponIdAndStatus(java.util.UUID couponId, String status);
}
