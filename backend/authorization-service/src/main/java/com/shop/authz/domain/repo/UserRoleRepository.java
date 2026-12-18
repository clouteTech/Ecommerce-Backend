package com.shop.authz.domain.repo;

import com.shop.authz.domain.Entities.UserRole;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRoleRepository extends JpaRepository<UserRole, UUID> {
    List<UserRole> findByUserIdAndRevokedAtIsNull(UUID userId);
    boolean existsByUserIdAndRoleIdAndRevokedAtIsNull(UUID userId, UUID roleId);
    long countByRoleIdAndRevokedAtIsNull(UUID roleId);
    /** Any row, revoked or not: used so that a revoked default role is never silently re-granted. */
    boolean existsByUserIdAndRoleId(UUID userId, UUID roleId);
    Page<UserRole> findByUserId(UUID userId, Pageable p);
    Page<UserRole> findByRevokedAtIsNull(Pageable p);
}
