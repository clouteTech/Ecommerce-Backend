package com.shop.authz.domain.repo;

import com.shop.authz.domain.Entities.AccessPolicy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AccessPolicyRepository extends JpaRepository<AccessPolicy, UUID> {
    List<AccessPolicy> findByPermissionIdAndStatusOrderByPriorityDesc(UUID permissionId, String status);
    boolean existsByCode(String code);
}
