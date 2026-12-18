package com.shop.order.domain.repo;

import com.shop.order.domain.Entities.History;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HistoryRepository extends JpaRepository<History, java.util.UUID> {
    java.util.List<History> findByOrderIdOrderByCreatedAtAsc(java.util.UUID orderId);
}
