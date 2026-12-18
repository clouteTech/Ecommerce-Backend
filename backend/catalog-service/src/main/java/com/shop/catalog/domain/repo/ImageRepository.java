package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.Image;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ImageRepository extends MongoRepository<Image, String> {
    java.util.List<Image> findByProductIdOrderBySortOrderAsc(String productId);
    java.util.List<Image> findByProductIdIn(java.util.Collection<String> ids);
}
