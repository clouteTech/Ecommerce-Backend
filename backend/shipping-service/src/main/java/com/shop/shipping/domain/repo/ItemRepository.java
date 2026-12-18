package com.shop.shipping.domain.repo;

import com.shop.shipping.domain.Entities.Item;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ItemRepository extends JpaRepository<Item, java.util.UUID> {
    java.util.List<Item> findByShipmentId(java.util.UUID id);
}
