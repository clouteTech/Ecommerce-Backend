package com.shop.customer.domain.repo;

import com.shop.customer.domain.Entities.WishlistItem;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WishlistRepository extends JpaRepository<WishlistItem, java.util.UUID> {
    java.util.List<WishlistItem> findByCustomerIdOrderByCreatedAtDesc(java.util.UUID customerId);
    java.util.Optional<WishlistItem> findByCustomerIdAndProductId(java.util.UUID customerId, String productId);
    long countByCustomerId(java.util.UUID customerId);
}
