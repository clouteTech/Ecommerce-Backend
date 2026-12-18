package com.shop.shipping.domain.repo;

import com.shop.shipping.domain.Entities.Event;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EventRepository extends JpaRepository<Event, java.util.UUID> {
    java.util.List<Event> findByShipmentIdOrderByCreatedAtAsc(java.util.UUID id);
}
