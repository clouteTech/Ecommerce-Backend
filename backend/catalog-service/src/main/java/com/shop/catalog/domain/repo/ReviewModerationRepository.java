package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.ReviewModeration;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ReviewModerationRepository extends MongoRepository<ReviewModeration, String> {
    java.util.List<ReviewModeration> findByReviewIdOrderByAtAsc(String reviewId);
}
