package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.Category;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface CategoryRepository extends MongoRepository<Category, String> {
    java.util.Optional<Category> findBySlug(String slug);
    java.util.List<Category> findByStatusOrderByNameAsc(String status);
    boolean existsByParentId(String parentId);
}
