package com.shop.catalog.domain;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/**
 * MongoDB documents of product_catalog_db. Approved core fields are listed first in each class; fields marked "technical" were
 * added for operation (timestamps, optimistic locking, moderation) and are documented in docs/db/product_catalog_db.md.
 */
public final class Docs {
    private Docs() {}

    public static String id() { return UUID.randomUUID().toString(); }

    @Document("categories") @Getter @Setter @NoArgsConstructor
    public static class Category {
        @Id private String id;
        private String name; private String slug; private String parentId; private String status = "ACTIVE";
        private Instant createdAt; private Instant updatedAt; // technical
    }

    public record HistoryEntry(String fromStatus, String toStatus, String reason, String changedBy, Instant at) {}
    public record Spec(String name, String value) {}
    public record Seo(String slug, String metaTitle, String metaDescription) {}

    @Document("products") @Getter @Setter @NoArgsConstructor
    public static class Product {
        @Id private String id;
        private String sellerId; private String categoryId; private String title; private String description; private String status = "DRAFT";
        private Instant createdAt;
        // technical / embedded details (specifications and SEO live inside the product document)
        private String taxClass = "STANDARD";   // technical: tax classification, set by an administrator (rates live in pricing_db.tax_rates)
        private String brand; private List<Spec> specifications = new ArrayList<>(); private Seo seo;
        private Map<String, String> attributes = new LinkedHashMap<>();   // values for the category's attribute definitions
        private String moderationRemarks; private BigDecimal minPrice; private double ratingAvg; private int ratingCount;
        private List<HistoryEntry> history = new ArrayList<>();
        private Instant updatedAt; @Version private Long version;
    }

    @Document("product_variants") @Getter @Setter @NoArgsConstructor
    public static class Variant {
        @Id private String id;
        private String productId; private String sku; private Map<String, String> attributes = new LinkedHashMap<>();
        private String status = "ACTIVE"; private Instant createdAt; // technical
    }

    @Document("product_images") @Getter @Setter @NoArgsConstructor
    public static class Image {
        @Id private String id;
        private String productId; private String objectKey; private boolean primary;
        private String contentType; private int sortOrder; private Instant createdAt; // technical
    }

    @Document("product_attributes") @Getter @Setter @NoArgsConstructor
    public static class Attribute {
        @Id private String id;
        private String categoryId; private String name; private String valueType; // TEXT, NUMBER, ENUM
        private List<String> options = new ArrayList<>(); private boolean required; private boolean filterable; private Instant createdAt; // technical
    }

    @Document("seller_offers") @Getter @Setter @NoArgsConstructor
    public static class Offer {
        @Id private String id;
        private String variantId; private String productId; private String sellerId; private BigDecimal price; private String currency = "INR"; private String status = "ACTIVE";
        private Instant createdAt; private Instant updatedAt; // technical
    }

    @Document("product_reviews") @Getter @Setter @NoArgsConstructor
    public static class Review {
        @Id private String id;
        private String productId; private String customerId; private int rating; private String comment; private String status = "PENDING";
        private Instant createdAt; // technical
        private int helpfulCount; private int notHelpfulCount; // technical (votes, kept in step with review_votes)
        private int reportCount; private List<String> reportReasons = new ArrayList<>(); private List<String> reporters = new ArrayList<>(); private String moderationNote; private Instant moderatedAt; // technical (moderation + reporting)
    }

    /** One vote per customer per review (unique index); helpful = true / false for "not helpful". */
    @Document("review_votes") @Getter @Setter @NoArgsConstructor
    public static class ReviewVote {
        @Id private String id;
        private String reviewId; private String customerId; private boolean helpful; private Instant createdAt; private Instant updatedAt;
    }

    /** Photos attached to a review; stored in MinIO, public only while the review is APPROVED. */
    @Document("review_images") @Getter @Setter @NoArgsConstructor
    public static class ReviewImage {
        @Id private String id;
        private String reviewId; private String objectKey; private String contentType; private long sizeBytes; private int sortOrder; private Instant createdAt;
    }

    /** Append-only trail of what happened to a review (submitted, approved, rejected, hidden after reports, image changes). */
    @Document("review_moderation_history") @Getter @Setter @NoArgsConstructor
    public static class ReviewModeration {
        @Id private String id;
        private String reviewId; private String action; private String note; private String actor; private Instant at;
    }
}
