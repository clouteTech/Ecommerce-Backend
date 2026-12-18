package com.shop.cart.domain.repo;

import com.shop.cart.domain.Entities.Item;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ItemRepository extends JpaRepository<Item, java.util.UUID> {
    java.util.List<Item> findByCartIdOrderByUpdatedAtAsc(java.util.UUID cartId);
    java.util.Optional<Item> findByCartIdAndSku(java.util.UUID cartId, String sku);
    java.util.Optional<Item> findByIdAndCartId(java.util.UUID id, java.util.UUID cartId);
    void deleteByCartId(java.util.UUID cartId);
}
