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

public interface DeliveryEstimateRepository extends JpaRepository<DeliveryEstimate, UUID> {
    Optional<DeliveryEstimate> findByOrderRef(String orderRef);
    Optional<DeliveryEstimate> findFirstByOrderIdOrderByCreatedAtDesc(UUID orderId);
    @Modifying @Transactional
    @Query("update DeliveryEstimate e set e.status = 'EXPIRED', e.updatedAt = CURRENT_TIMESTAMP where e.status = 'QUOTED' and e.createdAt < :before")
    int expireQuotesBefore(@Param("before") Instant before);
}
