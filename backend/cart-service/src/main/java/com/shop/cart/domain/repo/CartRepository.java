package com.shop.cart.domain.repo;

import com.shop.cart.domain.Entities.Cart;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CartRepository extends JpaRepository<Cart, java.util.UUID> {
    java.util.Optional<Cart> findByUserIdAndStatus(java.util.UUID userId, String status);
    java.util.List<Cart> findByStatusAndExpiresAtBefore(String status, java.time.Instant t);
}
