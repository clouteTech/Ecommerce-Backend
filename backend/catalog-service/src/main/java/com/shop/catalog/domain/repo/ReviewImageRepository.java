package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.ReviewImage;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ReviewImageRepository extends MongoRepository<ReviewImage, String> {
    java.util.List<ReviewImage> findByReviewIdOrderBySortOrderAsc(String reviewId);
    java.util.List<ReviewImage> findByReviewIdIn(java.util.Collection<String> reviewIds);
    long countByReviewId(String reviewId);
}
