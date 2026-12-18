package com.shop.admin.domain.repo;

import com.shop.admin.domain.Entities.SellerApproval;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SellerApprovalRepository extends JpaRepository<SellerApproval, java.util.UUID> {
    java.util.List<SellerApproval> findBySellerIdOrderByDecidedAtDesc(java.util.UUID sellerId);
}
