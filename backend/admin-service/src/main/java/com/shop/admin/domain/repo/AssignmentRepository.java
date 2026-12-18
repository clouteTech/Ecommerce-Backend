package com.shop.admin.domain.repo;

import com.shop.admin.domain.Entities.Assignment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AssignmentRepository extends JpaRepository<Assignment, java.util.UUID> {
    java.util.List<Assignment> findByAdminIdOrderByCreatedAtDesc(java.util.UUID adminId);
    java.util.List<Assignment> findByAdminIdAndRevokedAtIsNull(java.util.UUID adminId);
    boolean existsByAdminIdAndScopeTypeAndScopeValueAndRevokedAtIsNull(java.util.UUID adminId, String scopeType, java.util.UUID scopeValue);
}
