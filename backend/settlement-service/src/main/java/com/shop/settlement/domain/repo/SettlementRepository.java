package com.shop.settlement.domain.repo;

import com.shop.settlement.domain.Entities.Settlement;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SettlementRepository extends JpaRepository<Settlement, java.util.UUID> {
    @org.springframework.data.jpa.repository.Query("select s from SellerSettlement s where (:seller = '' or s.sellerId = :seller) and (:status = '' or s.status = :status) order by s.createdAt desc")
    org.springframework.data.domain.Page<Settlement> search(@org.springframework.data.repository.query.Param("seller") String seller, @org.springframework.data.repository.query.Param("status") String status, org.springframework.data.domain.Pageable p);
    long countByStatus(String s);
}
