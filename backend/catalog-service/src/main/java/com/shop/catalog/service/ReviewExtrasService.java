package com.shop.catalog.service;

import com.shop.catalog.domain.Docs;
import com.shop.catalog.domain.Docs.Review;
import com.shop.catalog.domain.Docs.ReviewImage;
import com.shop.catalog.domain.Docs.ReviewModeration;
import com.shop.catalog.domain.Docs.ReviewVote;
import com.shop.catalog.domain.repo.ReviewImageRepository;
import com.shop.catalog.domain.repo.ReviewModerationRepository;
import com.shop.catalog.domain.repo.ReviewRepository;
import com.shop.catalog.domain.repo.ReviewVoteRepository;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.*;

/** Helpful / not helpful votes, review photos and the moderation trail. */
@Service
public class ReviewExtrasService {
    static final int MAX_IMAGES = 3;
    private final ReviewRepository reviews; private final ReviewVoteRepository votes; private final ReviewImageRepository images; private final ReviewModerationRepository trail;
    private final ImageStorage storage; private final Downstream down; private final MongoTemplate mongo; private final ReviewService reviewService;

    public ReviewExtrasService(ReviewRepository reviews, ReviewVoteRepository votes, ReviewImageRepository images, ReviewModerationRepository trail, ImageStorage storage, Downstream down, MongoTemplate mongo, ReviewService reviewService) {
        this.reviews = reviews; this.votes = votes; this.images = images; this.trail = trail; this.storage = storage; this.down = down; this.mongo = mongo; this.reviewService = reviewService;
    }

    public record VoteResult(String reviewId, int helpfulCount, int notHelpfulCount, Boolean myVote) {}
    public record ImageView(String id, String reviewId, String contentType, long sizeBytes, int sortOrder) {}
    public record ImageFile(byte[] bytes, String contentType) {}

    // ---- votes ----
    private Review approved(String id) { return reviews.findById(id).filter(r -> "APPROVED".equals(r.getStatus())).orElseThrow(() -> ApiException.notFound("REVIEW_NOT_FOUND", "Review not found")); }

    /** Recount from the vote documents so concurrent votes can never leave the counters off. */
    private VoteResult recount(String reviewId, Boolean mine) {
        int up = (int) votes.countByReviewIdAndHelpful(reviewId, true), dn = (int) votes.countByReviewIdAndHelpful(reviewId, false);
        mongo.updateFirst(Query.query(Criteria.where("_id").is(reviewId)), new Update().set("helpfulCount", up).set("notHelpfulCount", dn), Review.class);
        return new VoteResult(reviewId, up, dn, mine);
    }

    public VoteResult vote(AuthUser u, String reviewId, boolean helpful) {
        Review r = approved(reviewId); String me = u.userId().toString();
        if (r.getCustomerId().equals(me)) throw ApiException.badRequest("OWN_REVIEW", "You cannot vote on your own review");
        ReviewVote v = votes.findByReviewIdAndCustomerId(reviewId, me).orElse(null);
        if (v == null) { v = new ReviewVote(); v.setId(Docs.id()); v.setReviewId(reviewId); v.setCustomerId(me); v.setCreatedAt(Instant.now()); }
        v.setHelpful(helpful); v.setUpdatedAt(Instant.now());
        try { votes.save(v); } catch (DuplicateKeyException e) { /* a parallel identical vote won; the recount below is still right */ }
        return recount(reviewId, helpful);
    }

    public VoteResult withdraw(AuthUser u, String reviewId) {
        reviews.findById(reviewId).orElseThrow(() -> ApiException.notFound("REVIEW_NOT_FOUND", "Review not found"));
        votes.findByReviewIdAndCustomerId(reviewId, u.userId().toString()).ifPresent(votes::delete);
        return recount(reviewId, null);
    }

    /** My votes on a product's reviews: reviewId -> helpful. */
    public Map<String, Boolean> myVotes(AuthUser u, String productId) {
        List<String> ids = reviews.findByProductIdAndStatus(productId, "APPROVED").stream().map(Review::getId).toList();
        Map<String, Boolean> m = new LinkedHashMap<>(); votes.findByCustomerIdAndReviewIdIn(u.userId().toString(), ids).forEach(v -> m.put(v.getReviewId(), v.isHelpful())); return m;
    }

    // ---- images ----
    private Review owned(AuthUser u, String reviewId) {
        Review r = reviews.findById(reviewId).filter(x -> x.getCustomerId().equals(u.userId().toString())).orElseThrow(() -> ApiException.notFound("REVIEW_NOT_FOUND", "Review not found"));
        if ("REJECTED".equals(r.getStatus())) throw ApiException.conflict("REVIEW_REJECTED", "This review was rejected, so photos cannot be changed");
        return r;
    }
    private ImageView view(ReviewImage i) { return new ImageView(i.getId(), i.getReviewId(), i.getContentType(), i.getSizeBytes(), i.getSortOrder()); }

    public List<ImageView> myImages(AuthUser u, String reviewId) { owned(u, reviewId); return images.findByReviewIdOrderBySortOrderAsc(reviewId).stream().map(this::view).toList(); }

    public ImageView addImage(AuthUser u, String reviewId, MultipartFile file) throws IOException {
        Review r = owned(u, reviewId);
        if (file == null || file.isEmpty()) throw ApiException.badRequest("FILE_REQUIRED", "Choose an image to upload");
        if (file.getSize() > ImageStorage.MAX_BYTES) throw new ApiException(org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "The image is larger than 5 MB");
        if (images.countByReviewId(reviewId) >= MAX_IMAGES) throw ApiException.conflict("TOO_MANY_IMAGES", "A review can have at most " + MAX_IMAGES + " photos");
        byte[] bytes = file.getBytes(); String id = Docs.id(); String key = "reviews/" + reviewId + "/" + id;
        String type = storage.put(key, bytes);                       // checks the real file type, not the name or the declared content type
        ReviewImage i = new ReviewImage(); i.setId(id); i.setReviewId(reviewId); i.setObjectKey(key); i.setContentType(type); i.setSizeBytes(bytes.length); i.setSortOrder((int) images.countByReviewId(reviewId)); i.setCreatedAt(Instant.now());
        images.save(i);
        if ("APPROVED".equals(r.getStatus())) {   // a new photo on an already published review is checked again before it is shown
            r.setStatus("PENDING"); r.setModerationNote("Re-checked after a new photo was added"); reviews.save(r); reviewService.recompute(r.getProductId());
            reviewService.record(reviewId, "IMAGE_ADDED_RECHECK", "New photo added to a published review", "customer");
        } else reviewService.record(reviewId, "IMAGE_ADDED", null, "customer");
        return view(i);
    }

    public void deleteImage(AuthUser u, String reviewId, String imageId) {
        owned(u, reviewId);
        ReviewImage i = images.findById(imageId).filter(x -> x.getReviewId().equals(reviewId)).orElseThrow(() -> ApiException.notFound("IMAGE_NOT_FOUND", "Photo not found"));
        images.delete(i); storage.delete(i.getObjectKey()); reviewService.record(reviewId, "IMAGE_REMOVED", null, "customer");
    }

    private ImageFile file(String reviewId, String imageId) {
        ReviewImage i = images.findById(imageId).filter(x -> x.getReviewId().equals(reviewId)).orElseThrow(() -> ApiException.notFound("IMAGE_NOT_FOUND", "Photo not found"));
        return new ImageFile(storage.get(i.getObjectKey()), i.getContentType());
    }
    /** Anyone: only while the review is published. */
    public ImageFile publicFile(String reviewId, String imageId) { approved(reviewId); return file(reviewId, imageId); }
    /** The author, whatever the review status. */
    public ImageFile ownFile(AuthUser u, String reviewId, String imageId) { owned(u, reviewId); return file(reviewId, imageId); }
    /** Moderators, to judge a review before it is published. */
    public ImageFile moderatorFile(AuthUser u, String reviewId, String imageId) { down.require(u.userId(), u.userType(), "MODERATE_PRODUCTS", Map.of()); reviews.findById(reviewId).orElseThrow(() -> ApiException.notFound("REVIEW_NOT_FOUND", "Review not found")); return file(reviewId, imageId); }
    public List<ImageView> moderatorImages(AuthUser u, String reviewId) { down.require(u.userId(), u.userType(), "MODERATE_PRODUCTS", Map.of()); return images.findByReviewIdOrderBySortOrderAsc(reviewId).stream().map(this::view).toList(); }

    public List<ReviewModeration> history(AuthUser u, String reviewId) { down.require(u.userId(), u.userType(), "MODERATE_PRODUCTS", Map.of()); return trail.findByReviewIdOrderByAtAsc(reviewId); }
}
