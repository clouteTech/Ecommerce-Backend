package com.shop.seller.domain.repo;

import com.shop.seller.domain.Entities.KycDocument;
import org.springframework.data.jpa.repository.JpaRepository;

public interface KycDocumentRepository extends JpaRepository<KycDocument, java.util.UUID> {
    java.util.List<KycDocument> findBySellerIdOrderByCreatedAtAsc(java.util.UUID sellerId);
    java.util.Optional<KycDocument> findBySellerIdAndDocumentType(java.util.UUID sellerId, String type);
}
