package com.shop.cart.domain.repo;

import com.shop.cart.domain.Entities.Checkout;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CheckoutRepository extends JpaRepository<Checkout, java.util.UUID> {
    java.util.Optional<Checkout> findByUserIdAndIdempotencyKey(java.util.UUID userId, String key);
    java.util.Optional<Checkout> findByCartIdAndStatus(java.util.UUID cartId, String status);
    java.util.List<Checkout> findByStatusAndExpiresAtBefore(String status, java.time.Instant t);
    java.util.Optional<Checkout> findByIdAndUserId(java.util.UUID id, java.util.UUID userId);
}
