package com.shop.settlement.domain.repo;

import com.shop.settlement.domain.Entities.Applied;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppliedRepository extends JpaRepository<Applied, com.shop.settlement.domain.Entities.AppliedKey> {
    java.util.List<Applied> findBySettlementIdIsNull();
    java.util.List<Applied> findBySettlementId(java.util.UUID id);
}
