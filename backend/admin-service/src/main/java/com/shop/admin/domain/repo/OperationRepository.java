package com.shop.admin.domain.repo;

import com.shop.admin.domain.Entities.Operation;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OperationRepository extends JpaRepository<Operation, java.util.UUID> {
    java.util.Optional<Operation> findByIdempotencyKey(String key);
}
