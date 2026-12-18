package com.shop.shipping.delivery.repo;

import com.shop.shipping.delivery.domain.DeliveryEntities.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeliveryEstimationRuleRepository extends JpaRepository<DeliveryEstimationRule, UUID> {
    List<DeliveryEstimationRule> findByShippingMethodAndActiveTrueOrderByMinKmAsc(String method);
    List<DeliveryEstimationRule> findAllByOrderByShippingMethodAscMinKmAsc();
    @Modifying @Transactional @Query("update DeliveryEstimationRule r set r.active = false, r.updatedAt = CURRENT_TIMESTAMP where r.shippingMethod = :method and r.active = true")
    int deactivateMethod(@Param("method") String method);
}
