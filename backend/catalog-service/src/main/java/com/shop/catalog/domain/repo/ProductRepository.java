package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.Product;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ProductRepository extends MongoRepository<Product, String> {
    long countByStatus(String status);
    long countBySellerId(String sellerId);
    long countByCategoryId(String categoryId);
}
