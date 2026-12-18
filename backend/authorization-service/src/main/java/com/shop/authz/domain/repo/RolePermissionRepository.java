package com.shop.authz.domain.repo;

import com.shop.authz.domain.Entities.RolePermission;
import com.shop.authz.domain.Entities.RolePermissionId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface RolePermissionRepository extends JpaRepository<RolePermission, RolePermissionId> {
    List<RolePermission> findByRoleId(UUID roleId);
    List<RolePermission> findByRoleIdIn(Collection<UUID> roleIds);
    void deleteByRoleId(UUID roleId);
    List<RolePermission> findByPermissionId(UUID permissionId);
}