package com.shop.order.domain.repo;

import com.shop.order.domain.Entities.FulfilmentItem;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FulfilmentItemRepository extends JpaRepository<FulfilmentItem, java.util.UUID> {
    java.util.List<FulfilmentItem> findByFulfilmentIdIn(java.util.Collection<java.util.UUID> ids);
}
