package com.shop.catalog.config;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.validation.Validator;
import org.springframework.data.mongodb.core.CollectionOptions;
import org.springframework.stereotype.Component;

/**
 * Creates every approved collection with a $jsonSchema validator and its indexes (idempotent). Runs before the sample-data seeder.
 * Validators protect the data even if a bug or another client bypasses the service layer.
 */
@Component
@Order(1)
public class CollectionInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CollectionInitializer.class);
    private final MongoTemplate mongo;

    public CollectionInitializer(MongoTemplate mongo) { this.mongo = mongo; }

    private static Document schema(String json) { return new Document("$jsonSchema", Document.parse(json)); }

    private void create(String name, String schemaJson) {
        if (!mongo.collectionExists(name)) mongo.createCollection(name, CollectionOptions.empty().validator(Validator.document(schema(schemaJson))));
        else mongo.getDb().runCommand(new Document("collMod", name).append("validator", schema(schemaJson)).append("validationLevel", "moderate"));
    }

    @Override
    public void run(ApplicationArguments args) {
        create("categories", "{bsonType:'object',required:['name','slug','status'],properties:{name:{bsonType:'string',minLength:2,maxLength:100},slug:{bsonType:'string'},parentId:{bsonType:['string','null']},status:{enum:['ACTIVE','INACTIVE']}}}");
        create("products", "{bsonType:'object',required:['sellerId','categoryId','title','status','createdAt'],properties:{title:{bsonType:'string',minLength:3,maxLength:200},status:{enum:['DRAFT','PENDING_APPROVAL','CHANGES_REQUESTED','APPROVED','PUBLISHED','REJECTED','ARCHIVED']},minPrice:{bsonType:['decimal','null']}}}");
        create("product_variants", "{bsonType:'object',required:['productId','sku','status'],properties:{sku:{bsonType:'string',pattern:'^[A-Z0-9-]{3,40}$'},status:{enum:['ACTIVE','INACTIVE']}}}");
        create("product_images", "{bsonType:'object',required:['productId','objectKey','primary'],properties:{primary:{bsonType:'bool'}}}");
        create("product_attributes", "{bsonType:'object',required:['categoryId','name','valueType'],properties:{valueType:{enum:['TEXT','NUMBER','ENUM']}}}");
        create("seller_offers", "{bsonType:'object',required:['variantId','productId','sellerId','price','currency','status'],properties:{price:{bsonType:'decimal'},status:{enum:['ACTIVE','INACTIVE']}}}");
        create("product_reviews", "{bsonType:'object',required:['productId','customerId','rating','status'],properties:{rating:{bsonType:'int',minimum:1,maximum:5},status:{enum:['PENDING','APPROVED','REJECTED']}}}");

        create("review_votes", "{bsonType:'object',required:['reviewId','customerId','helpful'],properties:{helpful:{bsonType:'bool'}}}");
        create("review_images", "{bsonType:'object',required:['reviewId','objectKey','contentType'],properties:{sizeBytes:{bsonType:['int','long']}}}");
        create("review_moderation_history", "{bsonType:'object',required:['reviewId','action','at']}");
        mongo.indexOps("review_votes").ensureIndex(new Index().on("reviewId", Sort.Direction.ASC).on("customerId", Sort.Direction.ASC).unique());
        mongo.indexOps("review_images").ensureIndex(new Index().on("reviewId", Sort.Direction.ASC));
        mongo.indexOps("review_moderation_history").ensureIndex(new Index().on("reviewId", Sort.Direction.ASC).on("at", Sort.Direction.ASC));

        mongo.indexOps("categories").ensureIndex(new Index().on("slug", Sort.Direction.ASC).unique());
        mongo.indexOps("categories").ensureIndex(new Index().on("parentId", Sort.Direction.ASC));
        mongo.indexOps("products").ensureIndex(new Index().on("sellerId", Sort.Direction.ASC).on("status", Sort.Direction.ASC));
        mongo.indexOps("products").ensureIndex(new Index().on("status", Sort.Direction.ASC).on("categoryId", Sort.Direction.ASC).on("createdAt", Sort.Direction.DESC));
        mongo.indexOps("products").ensureIndex(new Index().on("status", Sort.Direction.ASC).on("minPrice", Sort.Direction.ASC));
        mongo.indexOps("products").ensureIndex(new Index().on("seo.slug", Sort.Direction.ASC).unique().sparse());
        mongo.indexOps("product_variants").ensureIndex(new Index().on("sku", Sort.Direction.ASC).unique());
        mongo.indexOps("product_variants").ensureIndex(new Index().on("productId", Sort.Direction.ASC));
        mongo.indexOps("product_images").ensureIndex(new Index().on("productId", Sort.Direction.ASC).on("sortOrder", Sort.Direction.ASC));
        mongo.indexOps("product_attributes").ensureIndex(new Index().on("categoryId", Sort.Direction.ASC).on("name", Sort.Direction.ASC).unique());
        mongo.indexOps("seller_offers").ensureIndex(new Index().on("variantId", Sort.Direction.ASC).unique());
        mongo.indexOps("seller_offers").ensureIndex(new Index().on("productId", Sort.Direction.ASC));
        mongo.indexOps("product_reviews").ensureIndex(new Index().on("productId", Sort.Direction.ASC).on("status", Sort.Direction.ASC));
        mongo.indexOps("product_reviews").ensureIndex(new Index().on("productId", Sort.Direction.ASC).on("customerId", Sort.Direction.ASC).unique());
        log.info("product_catalog_db collections, validators and indexes are in place");
    }
}
