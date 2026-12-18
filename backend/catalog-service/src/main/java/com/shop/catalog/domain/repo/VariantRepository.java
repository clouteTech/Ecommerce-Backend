package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.Variant;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface VariantRepository extends MongoRepository<Variant, String> {
    java.util.List<Variant> findByProductId(String productId);
    java.util.List<Variant> findByProductIdIn(java.util.Collection<String> ids);
    boolean existsBySku(String sku);
    java.util.Optional<Variant> findBySku(String sku);
}
