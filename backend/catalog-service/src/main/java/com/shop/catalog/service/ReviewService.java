package com.shop.catalog.service;

import com.shop.catalog.domain.Docs;
import com.shop.catalog.domain.Docs.*;
import com.shop.catalog.domain.repo.*;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventPublisher;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/** Product reviews: only verified buyers may write one, each is moderated before it shows, and the product's rating is recalculated from approved reviews. */
@Service
public class ReviewService {
    private final com.shop.common.client.ConfigLookup config; private final ReviewRepository reviews; private final ProductRepository products; private final Downstream down; private final InternalClient orders; private final EventPublisher events; private final com.shop.catalog.domain.repo.ReviewImageRepository reviewImages; private final com.shop.catalog.domain.repo.ReviewModerationRepository moderationLog;

    public ReviewService(ReviewRepository reviews, ProductRepository products, Downstream down, @Qualifier("orderClient") InternalClient orders, EventPublisher events, com.shop.common.client.ConfigLookup config, com.shop.catalog.domain.repo.ReviewImageRepository reviewImages, com.shop.catalog.domain.repo.ReviewModerationRepository moderationLog) { this.reviewImages = reviewImages; this.moderationLog = moderationLog; this.config = config; this.reviews = reviews; this.products = products; this.down = down; this.orders = orders; this.events = events; }

    record Verified(boolean verified) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}
    public record PublicReview(String id, int rating, String comment, Instant createdAt, int helpfulCount, int notHelpfulCount, List<String> imageIds) {}
    public record Summary(double average, int count, Map<Integer, Integer> distribution) {}

    void record(String reviewId, String action, String note, String actor) { com.shop.catalog.domain.Docs.ReviewModeration m = new com.shop.catalog.domain.Docs.ReviewModeration(); m.setId(Docs.id()); m.setReviewId(reviewId); m.setAction(action); m.setNote(note); m.setActor(actor); m.setAt(Instant.now()); moderationLog.save(m); }

    <T> PageResult<T> pg(Page<?> p, List<T> items) { return new PageResult<>(items, p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages()); }

    // ---- public ----
    public PageResult<PublicReview> publicList(String productId, int page, int size, String sort) {
        org.springframework.data.domain.Sort order = "helpful".equals(sort) ? org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Order.desc("helpfulCount"), org.springframework.data.domain.Sort.Order.desc("createdAt"))
                : "rating_high".equals(sort) ? org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Order.desc("rating"), org.springframework.data.domain.Sort.Order.desc("createdAt"))
                : "rating_low".equals(sort) ? org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Order.asc("rating"), org.springframework.data.domain.Sort.Order.desc("createdAt"))
                : org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Order.desc("createdAt"));
        Page<Review> p = reviews.findByProductIdAndStatus(productId, "APPROVED", PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 30), order));
        Map<String, List<String>> imgs = new HashMap<>(); reviewImages.findByReviewIdIn(p.getContent().stream().map(Review::getId).toList()).stream().sorted(Comparator.comparingInt(com.shop.catalog.domain.Docs.ReviewImage::getSortOrder)).forEach(i -> imgs.computeIfAbsent(i.getReviewId(), k -> new ArrayList<>()).add(i.getId()));
        return pg(p, p.getContent().stream().map(r -> new PublicReview(r.getId(), r.getRating(), r.getComment(), r.getCreatedAt(), r.getHelpfulCount(), r.getNotHelpfulCount(), imgs.getOrDefault(r.getId(), List.of()))).toList());
    }

    public Summary summary(String productId) {
        List<Review> ok = reviews.findByProductIdAndStatus(productId, "APPROVED"); Map<Integer, Integer> dist = new TreeMap<>(Comparator.reverseOrder()); for (int i = 1; i <= 5; i++) dist.put(i, 0);
        ok.forEach(r -> dist.merge(r.getRating(), 1, Integer::sum));
        double avg = ok.isEmpty() ? 0 : Math.round(ok.stream().mapToInt(Review::getRating).average().orElse(0) * 10) / 10.0;
        return new Summary(avg, ok.size(), dist);
    }

    // ---- customer ----
    public Review write(AuthUser u, String productId, int rating, String comment) {
        if (!config.flag("reviews_enabled", null, true)) throw ApiException.conflict("REVIEWS_DISABLED", "Reviews are temporarily switched off");
        down.require(u.userId(), u.userType(), "WRITE_REVIEW", Map.of());
        Product p = products.findById(productId).filter(x -> "PUBLISHED".equals(x.getStatus())).orElseThrow(() -> ApiException.notFound("PRODUCT_NOT_FOUND", "This product is not available"));
        Verified v = orders.get("/api/internal/orders/verified-purchase?userId=" + u.userId() + "&productId=" + p.getId(), Verified.class);
        if (v == null || !v.verified()) throw ApiException.forbidden("NOT_VERIFIED_PURCHASE", "Only customers who received this product can review it");
        if (reviews.findByProductIdAndCustomerId(productId, u.userId().toString()).isPresent()) throw ApiException.conflict("ALREADY_REVIEWED", "You have already reviewed this product");
        Review r = new Review(); r.setId(Docs.id()); r.setProductId(productId); r.setCustomerId(u.userId().toString()); r.setRating(rating); r.setComment(comment == null ? "" : comment.trim()); r.setCreatedAt(Instant.now());
        try { reviews.save(r); } catch (DuplicateKeyException e) { throw ApiException.conflict("ALREADY_REVIEWED", "You have already reviewed this product"); }
        record(r.getId(), "SUBMITTED", null, "customer");
        events.publish("ReviewSubmitted", r.getId(), Map.of("reviewId", r.getId(), "productId", productId, "title", p.getTitle()));
        return r;
    }

    public Optional<Review> mine(AuthUser u, String productId) { return reviews.findByProductIdAndCustomerId(productId, u.userId().toString()); }

    public Map<String, Boolean> canReview(AuthUser u, String productId) {
        boolean verified = orders.get("/api/internal/orders/verified-purchase?userId=" + u.userId() + "&productId=" + productId, Verified.class).verified();
        return Map.of("verified", verified, "alreadyReviewed", mine(u, productId).isPresent());
    }

    /** One report per customer per review; reviews that attract 3 reports are hidden pending moderator attention. */
    public void report(AuthUser u, String reviewId, String reason) {
        Review r = reviews.findById(reviewId).filter(x -> "APPROVED".equals(x.getStatus())).orElseThrow(() -> ApiException.notFound("REVIEW_NOT_FOUND", "Review not found"));
        if (r.getCustomerId().equals(u.userId().toString())) throw ApiException.badRequest("OWN_REVIEW", "You cannot report your own review");
        if (r.getReporters().contains(u.userId().toString())) throw ApiException.conflict("ALREADY_REPORTED", "You already reported this review");
        r.getReporters().add(u.userId().toString()); r.getReportReasons().add(reason.trim()); r.setReportCount(r.getReportCount() + 1);
        if (r.getReportCount() >= 3) { r.setStatus("PENDING"); r.setModerationNote("Hidden after repeated reports"); recompute(r.getProductId()); record(r.getId(), "HIDDEN_AFTER_REPORTS", "Three customers reported this review", "system"); }
        reviews.save(r);
    }

    // ---- moderation ----
    public record AdminRow(Review review, String productTitle) {}
    public PageResult<AdminRow> adminList(AuthUser u, String status, boolean reported, int page, int size) {
        down.require(u.userId(), u.userType(), "MODERATE_PRODUCTS", Map.of());
        PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50));
        Page<Review> p = reported ? reviews.findByReportCountGreaterThanOrderByReportCountDesc(0, pr) : reviews.findByStatusOrderByCreatedAtDesc(status == null || status.isBlank() ? "PENDING" : status, pr);
        Map<String, String> titles = new HashMap<>(); products.findAllById(p.getContent().stream().map(Review::getProductId).toList()).forEach(x -> titles.put(x.getId(), x.getTitle()));
        return pg(p, p.getContent().stream().map(r -> new AdminRow(r, titles.getOrDefault(r.getProductId(), "?"))).toList());
    }

    public Review decide(AuthUser u, String id, boolean approve, String note) {
        down.require(u.userId(), u.userType(), "MODERATE_PRODUCTS", Map.of());
        Review r = reviews.findById(id).orElseThrow(() -> ApiException.notFound("REVIEW_NOT_FOUND", "Review not found"));
        if (!approve && (note == null || note.trim().length() < 3)) throw ApiException.badRequest("NOTE_REQUIRED", "Explain why the review is rejected");
        r.setStatus(approve ? "APPROVED" : "REJECTED"); r.setModerationNote(note == null ? null : note.trim()); r.setModeratedAt(Instant.now()); if (approve) { r.setReportCount(0); r.getReporters().clear(); r.getReportReasons().clear(); }
        reviews.save(r); recompute(r.getProductId()); record(r.getId(), approve ? "APPROVED" : "REJECTED", note == null ? null : note.trim(), "moderator"); return r;
    }

    public Map<String, Long> stats(AuthUser u) { down.require(u.userId(), u.userType(), "MODERATE_PRODUCTS", Map.of()); return Map.of("pending", reviews.countByStatus("PENDING"), "approved", reviews.countByStatus("APPROVED"), "rejected", reviews.countByStatus("REJECTED")); }

    void recompute(String productId) {
        Summary s = summary(productId);
        products.findById(productId).ifPresent(p -> { p.setRatingAvg(s.average()); p.setRatingCount(s.count()); products.save(p); events.publish("ProductRatingChanged", productId, Map.of("productId", productId, "status", p.getStatus())); });
    }
}
