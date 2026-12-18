package com.shop.admin.domain.repo;

import com.shop.admin.domain.Entities.StatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StatusHistoryRepository extends JpaRepository<StatusHistory, java.util.UUID> {
    java.util.List<StatusHistory> findByAdminIdOrderByCreatedAtDesc(java.util.UUID adminId);
    java.util.List<StatusHistory> findTop10ByOrderByCreatedAtDesc();
}
