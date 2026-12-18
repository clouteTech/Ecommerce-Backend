package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.Attribute;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface AttributeRepository extends MongoRepository<Attribute, String> {
    java.util.List<Attribute> findByCategoryIdOrderByNameAsc(String categoryId);
    java.util.List<Attribute> findByCategoryIdIn(java.util.Collection<String> ids);
}
