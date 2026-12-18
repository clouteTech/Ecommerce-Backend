package com.shop.inventory.domain.repo;

import com.shop.inventory.domain.Entities.Movement;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface MovementRepository extends JpaRepository<Movement, UUID> {
    Page<Movement> findByItemIdOrderByCreatedAtDesc(UUID itemId, Pageable pageable);

    @Query("select m from InventoryMovement m where (:seller is null or m.itemId in (select i.id from InventoryItem i where i.sellerId = :seller)) and (:type = '' or m.movementType = :type) order by m.createdAt desc")
    Page<Movement> recent(@Param("seller") UUID seller, @Param("type") String type, Pageable pageable);
}
