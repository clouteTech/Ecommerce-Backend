package com.shop.authz.service;

import com.shop.authz.api.Dtos.*;
import com.shop.authz.domain.Entities.*;
import com.shop.authz.domain.repo.*;
import com.shop.authz.engine.PolicyEngine;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/** Decision side: "may this user do this?" = RBAC grant (roles -> permissions) refined by ABAC policies. */
@Service
public class AuthorizationService {

    private static final UUID SYSTEM = new UUID(0, 0);

    private final RoleRepository roles;
    private final PermissionRepository permissions;
    private final RolePermissionRepository rolePermissions;
    private final UserRoleRepository userRoles;
    private final AccessPolicyRepository policies;

    public AuthorizationService(RoleRepository roles, PermissionRepository permissions, RolePermissionRepository rolePermissions,
                                UserRoleRepository userRoles, AccessPolicyRepository policies) {
        this.roles = roles; this.permissions = permissions; this.rolePermissions = rolePermissions; this.userRoles = userRoles; this.policies = policies;
    }

    /** Active role entities of a user (inactive roles grant nothing). */
    List<Role> activeRoles(UUID userId) {
        List<UUID> ids = userRoles.findByUserIdAndRevokedAtIsNull(userId).stream().map(UserRole::getRoleId).toList();
        return roles.findAllById(ids).stream().filter(r -> "ACTIVE".equals(r.getStatus())).toList();
    }

    Set<String> permissionCodes(Collection<Role> userRolesList) {
        if (userRolesList.isEmpty()) return Set.of();
        Set<UUID> permIds = rolePermissions.findByRoleIdIn(userRolesList.stream().map(Role::getId).toList()).stream()
                .map(RolePermission::getPermissionId).collect(Collectors.toSet());
        return permissions.findAllById(permIds).stream().filter(p -> "ACTIVE".equals(p.getStatus())).map(Permission::getCode).collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * Self-service users (CUSTOMER / SELLER) get their default role lazily on first use, so registration does not
     * need a cross-service call. It is granted only if the user never had it: a revoked default role stays revoked,
     * and holding a custom role does not prevent the default one. Privileged roles are only assigned by a Super Admin.
     */
    @Transactional
    public MyAccess myAccess(UUID userId, String userType) {
        ensureDefaultRole(userId, userType);
        List<Role> active = activeRoles(userId);
        return new MyAccess(userId, active.stream().map(Role::getCode).sorted().toList(), List.copyOf(permissionCodes(active)));
    }

    private void ensureDefaultRole(UUID userId, String userType) {
        if (!"CUSTOMER".equals(userType) && !"SELLER".equals(userType)) return;
        roles.findByCode(userType)
                .filter(r -> "ACTIVE".equals(r.getStatus()) && !userRoles.existsByUserIdAndRoleId(userId, r.getId()))
                .ifPresent(r -> userRoles.save(new UserRole(userId, r.getId(), SYSTEM)));
    }

    @Transactional
    public CheckResponse check(CheckRequest r) {
        ensureDefaultRole(r.userId(), r.userType()); // default CUSTOMER/SELLER role on first use, whichever service asks first
        List<Role> active = activeRoles(r.userId());
        Set<String> granted = permissionCodes(active);
        if (!granted.contains(r.permission())) return new CheckResponse(false, "NOT_GRANTED", null);

        Map<String, Object> attrs = new HashMap<>();
        if (r.context() != null) attrs.putAll(r.context());
        attrs.put("subject.userId", r.userId().toString());
        if (r.userType() != null) attrs.put("subject.userType", r.userType());
        attrs.put("subject.roles", active.stream().map(Role::getCode).toList());

        UUID permId = permissions.findByCode(r.permission()).map(Permission::getId).orElse(null);
        List<PolicyEngine.Policy> ps = permId == null ? List.of() :
                policies.findByPermissionIdAndStatusOrderByPriorityDesc(permId, "ACTIVE").stream()
                        .map(p -> new PolicyEngine.Policy(p.getCode(), p.getEffect(), p.getCondition())).toList();
        PolicyEngine.Decision d = PolicyEngine.evaluate(ps, attrs);
        return new CheckResponse(d.allowed(), d.reason(), d.policy());
    }
}