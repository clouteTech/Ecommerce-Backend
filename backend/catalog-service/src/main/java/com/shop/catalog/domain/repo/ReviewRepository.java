package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.Review;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ReviewRepository extends MongoRepository<Review, String> {
    java.util.List<Review> findByProductId(String productId);
    java.util.Optional<Review> findByProductIdAndCustomerId(String productId, String customerId);
    org.springframework.data.domain.Page<Review> findByProductIdAndStatusOrderByCreatedAtDesc(String productId, String status, org.springframework.data.domain.Pageable p);
    org.springframework.data.domain.Page<Review> findByStatusOrderByCreatedAtDesc(String status, org.springframework.data.domain.Pageable p);
    org.springframework.data.domain.Page<Review> findByReportCountGreaterThanOrderByReportCountDesc(int n, org.springframework.data.domain.Pageable p);
    long countByStatus(String status);
    java.util.List<Review> findByProductIdAndStatus(String productId, String status);
    org.springframework.data.domain.Page<Review> findByProductIdAndStatus(String productId, String status, org.springframework.data.domain.Pageable p);
}
