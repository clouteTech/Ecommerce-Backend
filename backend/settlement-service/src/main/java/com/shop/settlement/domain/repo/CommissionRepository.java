package com.shop.settlement.domain.repo;

import com.shop.settlement.domain.Entities.Commission;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CommissionRepository extends JpaRepository<Commission, java.util.UUID> {
    boolean existsByOrderItemId(java.util.UUID id);
    java.util.Optional<Commission> findByOrderItemId(java.util.UUID id);
    java.util.List<Commission> findBySettlementId(java.util.UUID id);
    java.util.List<Commission> findBySellerIdAndSettlementIdIsNull(String sellerId);
    @org.springframework.data.jpa.repository.Query("select c from SellerCommission c where (:seller = '' or c.sellerId = :seller) and (:status = '' or c.status = :status) order by c.createdAt desc")
    org.springframework.data.domain.Page<Commission> search(@org.springframework.data.repository.query.Param("seller") String seller, @org.springframework.data.repository.query.Param("status") String status, org.springframework.data.domain.Pageable p);
    @org.springframework.data.jpa.repository.Query("select distinct c.sellerId from SellerCommission c where c.settlementId is null")
    java.util.List<String> sellersWithUnsettled();
}
