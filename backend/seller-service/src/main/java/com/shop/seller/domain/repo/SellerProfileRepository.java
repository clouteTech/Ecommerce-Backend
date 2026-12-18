package com.shop.seller.domain.repo;

import com.shop.seller.domain.Entities.SellerProfile;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SellerProfileRepository extends JpaRepository<SellerProfile, java.util.UUID> {
    java.util.Optional<SellerProfile> findByUserId(java.util.UUID userId);
    @org.springframework.data.jpa.repository.Query("select p from SellerProfile p where (:status = '' or p.status = :status) and (:q = '' or lower(p.businessName) like lower(concat('%', :q, '%')) or lower(p.sellerCode) like lower(concat('%', :q, '%')))")
    org.springframework.data.domain.Page<SellerProfile> search(@org.springframework.data.repository.query.Param("status") String status, @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    long countByStatus(String status);
    java.util.List<SellerProfile> findTop500ByStatusOrderByBusinessNameAsc(String status);
}
