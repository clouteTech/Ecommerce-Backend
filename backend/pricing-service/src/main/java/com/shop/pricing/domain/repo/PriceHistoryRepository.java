package com.shop.pricing.domain.repo;

import com.shop.pricing.domain.Entities.PriceHistory;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PriceHistoryRepository extends JpaRepository<PriceHistory, java.util.UUID> {
    @org.springframework.data.jpa.repository.Query("select h from PriceHistory h where (:seller is null or h.sellerId = :seller) and (:sku = '' or h.sku = :sku) order by h.createdAt desc")
    org.springframework.data.domain.Page<PriceHistory> search(@org.springframework.data.repository.query.Param("seller") java.util.UUID seller, @org.springframework.data.repository.query.Param("sku") String sku, org.springframework.data.domain.Pageable pageable);
}
