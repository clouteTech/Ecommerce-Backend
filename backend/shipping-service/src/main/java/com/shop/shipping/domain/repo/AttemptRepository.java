package com.shop.shipping.domain.repo;

import com.shop.shipping.domain.Entities.Attempt;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AttemptRepository extends JpaRepository<Attempt, java.util.UUID> {
    java.util.List<Attempt> findByShipmentIdOrderByAttemptNoAsc(java.util.UUID id);
}
