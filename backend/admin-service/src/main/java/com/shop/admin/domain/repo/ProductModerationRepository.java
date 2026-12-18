package com.shop.admin.domain.repo;

import com.shop.admin.domain.Entities.ProductModeration;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductModerationRepository extends JpaRepository<ProductModeration, java.util.UUID> {
    java.util.List<ProductModeration> findByProductIdOrderByCreatedAtDesc(java.util.UUID productId);
}
