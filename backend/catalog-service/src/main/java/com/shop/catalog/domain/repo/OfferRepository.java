package com.shop.catalog.domain.repo;

import com.shop.catalog.domain.Docs.Offer;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface OfferRepository extends MongoRepository<Offer, String> {
    java.util.List<Offer> findByProductId(String productId);
    java.util.List<Offer> findByProductIdIn(java.util.Collection<String> ids);
    java.util.Optional<Offer> findByVariantId(String variantId);
}
