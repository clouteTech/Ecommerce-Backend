package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.ReviewVote;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ReviewVoteRepository extends MongoRepository<ReviewVote, String> {
    java.util.Optional<ReviewVote> findByReviewIdAndCustomerId(String reviewId, String customerId);
    long countByReviewIdAndHelpful(String reviewId, boolean helpful);
    java.util.List<ReviewVote> findByCustomerIdAndReviewIdIn(String customerId, java.util.Collection<String> reviewIds);
}
