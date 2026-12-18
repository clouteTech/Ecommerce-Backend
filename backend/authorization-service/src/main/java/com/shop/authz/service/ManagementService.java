package com.shop.authz.service;

import com.shop.authz.api.Dtos.*;
import com.shop.authz.domain.Entities.*;
import com.shop.authz.domain.repo.*;
import com.shop.common.web.ApiException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Super Admin operations on roles, permissions, assignments and policies. Every mutation is audited. */
@Service
public class ManagementService {

    private final RoleRepository roles;
    private final PermissionRepository permissions;
    private final RolePermissionRepository rolePermissions;
    private final UserRoleRepository userRoles;
    private final AccessPolicyRepository policies;
    private final AuditRepository audit;

    private final UserDirectory users;

    public ManagementService(RoleRepository roles, PermissionRepository permissions, RolePermissionRepository rolePermissions,
                             UserRoleRepository userRoles, AccessPolicyRepository policies, AuditRepository audit, UserDirectory users) {
        this.users = users;
        this.roles = roles; this.permissions = permissions; this.rolePermissions = rolePermissions;
        this.userRoles = userRoles; this.policies = policies; this.audit = audit;
    }

    // ---------------------------------------------------------------- roles

    @Transactional(readOnly = true)
    public List<RoleView> listRoles() { return listRoles(null, null); }

    @Transactional(readOnly = true)
    public List<RoleView> listRoles(String q, String status) {
        Map<UUID, String> permCodes = permissions.findAll().stream().collect(Collectors.toMap(Permission::getId, Permission::getCode));
        Map<UUID, List<String>> byRole = rolePermissions.findAll().stream().collect(Collectors.groupingBy(RolePermission::getRoleId,
                Collectors.mapping(rp -> permCodes.get(rp.getPermissionId()), Collectors.toList())));
        return roles.findAll().stream().filter(r -> matches(q, r.getCode(), r.getName(), r.getDescription())).filter(r -> isStatus(status, r.getStatus()))
                .sorted(Comparator.comparing(Role::isSystem).reversed().thenComparing(Role::getCode))
                .map(r -> view(r, byRole.getOrDefault(r.getId(), List.of()).stream().sorted().toList())).toList();
    }

    @Transactional(readOnly = true)
    public RoleView getRole(UUID id) { return view(role(id)); }

    @Transactional(readOnly = true)
    public List<PermissionView> rolePermissionList(UUID roleId) {
        role(roleId);
        List<UUID> ids = rolePermissions.findByRoleId(roleId).stream().map(RolePermission::getPermissionId).toList();
        return permissions.findAllById(ids).stream().sorted(Comparator.comparing(Permission::getCode)).map(ManagementService::view).toList();
    }

    /** Additive and idempotent: permissions the role already holds are skipped. All or nothing. */
    @Transactional
    public RoleView addRolePermissions(UUID actor, UUID roleId, List<UUID> permissionIds) {
        Role role = editableRole(roleId);
        Set<UUID> held = rolePermissions.findByRoleId(roleId).stream().map(RolePermission::getPermissionId).collect(Collectors.toSet());
        Set<UUID> wanted = new LinkedHashSet<>(permissionIds);
        List<Permission> found = permissions.findAllById(wanted);
        if (found.size() != wanted.size()) throw ApiException.badRequest("UNKNOWN_PERMISSION", "One or more permission ids do not exist");
        List<Permission> toAdd = found.stream().filter(p -> !held.contains(p.getId())).toList();
        toAdd.forEach(ManagementService::requireGrantable);
        if (toAdd.isEmpty()) return view(role);
        toAdd.forEach(p -> rolePermissions.save(new RolePermission(roleId, p.getId())));
        touch(role);
        record(actor, "ROLE_PERMISSIONS_ADDED", roleId, null, null, null, Map.of("permissions", toAdd.stream().map(Permission::getCode).sorted().toList()));
        return view(role);
    }

    @Transactional
    public RoleView removeRolePermission(UUID actor, UUID roleId, UUID permissionId) {
        Role role = editableRole(roleId);
        RolePermission link = rolePermissions.findByRoleId(roleId).stream().filter(x -> x.getPermissionId().equals(permissionId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("GRANT_NOT_FOUND", "The role does not hold this permission"));
        rolePermissions.delete(link);
        rolePermissions.flush();
        touch(role);
        record(actor, "ROLE_PERMISSION_REMOVED", roleId, permissionId, null, null, null);
        return view(role);
    }

    @Transactional
    public RoleView createRole(UUID actor, RoleRequest r) {
        if (roles.existsByCode(r.code())) throw ApiException.conflict("ROLE_EXISTS", "Role code already exists");
        Role draft = new Role(r.code(), r.name());
        draft.setDescription(r.description());
        Role role = roles.save(draft);
        record(actor, "ROLE_CREATED", role.getId(), null, null, null, Map.of("code", role.getCode(), "name", role.getName()));
        return view(role);
    }

    @Transactional
    public RoleView updateRole(UUID actor, UUID id, RoleUpdate u) {
        Role role = role(id);
        if ("SUPER_ADMIN".equals(role.getCode())) throw ApiException.forbidden("ROLE_LOCKED", "The SUPER_ADMIN role cannot be changed");
        if (u.version() != null && !u.version().equals(role.getVersion())) throw stale();
        String newStatus = u.status() == null ? role.getStatus() : u.status();
        if (role.isSystem() && "INACTIVE".equals(newStatus)) throw ApiException.forbidden("SYSTEM_ROLE", "System roles cannot be deactivated");
        Map<String, Object> before = Map.of("name", role.getName(), "status", role.getStatus());
        role.setName(u.name());
        role.setStatus(newStatus);
        if (u.description() != null) role.setDescription(u.description());
        roles.save(role);
        record(actor, "ROLE_UPDATED", id, null, null, before, Map.of("name", role.getName(), "status", role.getStatus()));
        return view(role);
    }

    /** Roles are never hard-deleted (audit rows reference them): deleting deactivates, and is refused while users hold the role. */
    @Transactional
    public void deactivateRole(UUID actor, UUID id) {
        Role role = role(id);
        if (role.isSystem()) throw ApiException.forbidden("SYSTEM_ROLE", "System roles cannot be deleted");
        if (userRoles.countByRoleIdAndRevokedAtIsNull(id) > 0) throw ApiException.conflict("ROLE_IN_USE", "Revoke all assignments of this role first");
        role.setStatus("INACTIVE");
        roles.save(role);
        record(actor, "ROLE_DEACTIVATED", id, null, null, Map.of("status", "ACTIVE"), Map.of("status", "INACTIVE"));
    }

    @Transactional
    public RoleView setRolePermissions(UUID actor, UUID roleId, List<String> codes) {
        Role role = editableRole(roleId);
        Set<String> wanted = new TreeSet<>(codes);
        List<Permission> found = permissions.findByCodeIn(wanted);
        if (found.size() != wanted.size()) {
            Set<String> have = found.stream().map(Permission::getCode).collect(Collectors.toSet());
            wanted.removeAll(have);
            throw ApiException.badRequest("UNKNOWN_PERMISSION", "Unknown permission(s): " + wanted);
        }
        found.stream().filter(Permission::isSuperAdminOnly).findFirst().ifPresent(p -> {
            throw ApiException.badRequest("SUPER_ADMIN_ONLY_PERMISSION", p.getCode() + " can only be held by SUPER_ADMIN");
        });
        Set<UUID> held = rolePermissions.findByRoleId(roleId).stream().map(RolePermission::getPermissionId).collect(Collectors.toSet());
        found.stream().filter(p -> !held.contains(p.getId())).forEach(ManagementService::requireGrantable);
        List<String> before = view(role).permissions();
        rolePermissions.deleteByRoleId(roleId);
        rolePermissions.flush();
        found.forEach(p -> rolePermissions.save(new RolePermission(roleId, p.getId())));
        touch(role);
        record(actor, "ROLE_PERMISSIONS_SET", roleId, null, null, Map.of("permissions", before), Map.of("permissions", new TreeSet<>(codes)));
        return view(role);
    }

    // ---------------------------------------------------------------- permissions

    @Transactional(readOnly = true)
    public List<PermissionView> listPermissions() { return listPermissions(null, null, null); }

    @Transactional(readOnly = true)
    public List<PermissionView> listPermissions(String q, String status, String resource) {
        return permissions.findAll().stream()
                .filter(p -> matches(q, p.getCode(), p.getName(), p.getDescription())).filter(p -> isStatus(status, p.getStatus()))
                .filter(p -> resource == null || resource.isBlank() || resource.equalsIgnoreCase(p.getResource()))
                .sorted(Comparator.comparing(Permission::getCode)).map(ManagementService::view).toList();
    }

    @Transactional(readOnly = true)
    public PermissionView getPermission(UUID id) { return view(permission(id)); }

    @Transactional(readOnly = true)
    public List<RoleView> rolesOfPermission(UUID permissionId) {
        permission(permissionId);
        List<UUID> ids = rolePermissions.findByPermissionId(permissionId).stream().map(RolePermission::getRoleId).toList();
        return roles.findAllById(ids).stream().sorted(Comparator.comparing(Role::getCode)).map(this::view).toList();
    }

    @Transactional
    public PermissionView createPermission(UUID actor, PermissionRequest r) {
        if (permissions.existsByCode(r.code())) throw ApiException.conflict("PERMISSION_EXISTS", "Permission code already exists");
        Permission draft = new Permission(r.code(), r.description(), r.superAdminOnly());
        describe(draft, r.name(), r.resource(), r.action());
        Permission p = permissions.save(draft);
        // The SUPER_ADMIN role always holds every permission in the catalogue.
        roles.findByCode("SUPER_ADMIN").ifPresent(sa -> rolePermissions.save(new RolePermission(sa.getId(), p.getId())));
        record(actor, "PERMISSION_CREATED", null, p.getId(), null, null, Map.of("code", p.getCode(), "superAdminOnly", p.isSuperAdminOnly()));
        return view(p);
    }

    @Transactional
    public PermissionView updatePermission(UUID actor, UUID id, PermissionUpdate u) {
        Permission p = permission(id);
        Map<String, Object> before = Map.of("description", p.getDescription());
        p.setDescription(u.description());
        describe(p, u.name(), u.resource(), u.action());
        permissions.save(p);
        record(actor, "PERMISSION_UPDATED", null, id, null, before, Map.of("description", p.getDescription()));
        return view(p);
    }

    /** An inactive permission grants nothing to anyone and cannot be newly assigned. Built-in ones are protected. */
    @Transactional
    public PermissionView setPermissionStatus(UUID actor, UUID id, String status) {
        Permission p = permission(id);
        if (p.isSystem() && "INACTIVE".equals(status)) throw ApiException.forbidden("SYSTEM_PERMISSION", "Built-in permissions cannot be deactivated");
        if (status.equals(p.getStatus())) return view(p);
        String before = p.getStatus();
        p.setStatus(status);
        permissions.save(p);
        record(actor, "PERMISSION_STATUS_CHANGED", null, id, null, Map.of("status", before), Map.of("status", status));
        return view(p);
    }

    // ---------------------------------------------------------------- assignments

    @Transactional
    public AssignmentView assign(UUID actor, AssignRequest r) {
        if (r.userId().equals(actor)) throw ApiException.forbidden("SELF_ASSIGNMENT", "Nobody can assign a role to themselves");
        Role role = role(r.roleId());
        if (!"ACTIVE".equals(role.getStatus())) throw ApiException.badRequest("ROLE_INACTIVE", "Role is inactive");
        if ("SUPER_ADMIN".equals(role.getCode())) throw ApiException.forbidden("SUPER_ADMIN_NOT_ASSIGNABLE", "The SUPER_ADMIN role cannot be assigned");
        users.requireActive(r.userId());
        if (userRoles.existsByUserIdAndRoleIdAndRevokedAtIsNull(r.userId(), r.roleId())) throw ApiException.conflict("ALREADY_ASSIGNED", "User already holds this role");
        UserRole ur = userRoles.save(new UserRole(r.userId(), r.roleId(), actor));
        record(actor, "ROLE_ASSIGNED", role.getId(), null, r.userId(), null, Map.of("role", role.getCode()));
        return view(ur, role.getCode());
    }

    /** Called by admin-service when a new Admin is created. Idempotent; never grants SUPER_ADMIN. */
    @Transactional
    public AssignmentView assignByCode(UUID actor, UUID userId, String roleCode) {
        Role role = roles.findByCode(roleCode).orElseThrow(() -> ApiException.notFound("ROLE_NOT_FOUND", "Role not found"));
        if ("SUPER_ADMIN".equals(role.getCode())) throw ApiException.forbidden("SUPER_ADMIN_NOT_ASSIGNABLE", "The SUPER_ADMIN role cannot be assigned");
        if (userId.equals(actor)) throw ApiException.forbidden("SELF_ASSIGNMENT", "Nobody can assign a role to themselves");
        var existing = userRoles.findByUserIdAndRevokedAtIsNull(userId).stream().filter(x -> x.getRoleId().equals(role.getId())).findFirst();
        if (existing.isPresent()) return view(existing.get(), role.getCode());
        UserRole ur = userRoles.save(new UserRole(userId, role.getId(), actor));
        record(actor, "ROLE_ASSIGNED", role.getId(), null, userId, null, Map.of("role", role.getCode()));
        return view(ur, role.getCode());
    }

    @Transactional
    public void revoke(UUID actor, UUID assignmentId) {
        UserRole ur = userRoles.findById(assignmentId).orElseThrow(() -> ApiException.notFound("ASSIGNMENT_NOT_FOUND", "Assignment not found"));
        if (ur.getRevokedAt() != null) throw ApiException.conflict("ALREADY_REVOKED", "Assignment already revoked");
        if (ur.getUserId().equals(actor)) throw ApiException.forbidden("SELF_REVOCATION", "You cannot change your own roles");
        Role role = role(ur.getRoleId());
        if ("SUPER_ADMIN".equals(role.getCode())) throw ApiException.forbidden("SUPER_ADMIN_LOCKED", "The SUPER_ADMIN assignment cannot be revoked");
        ur.setRevokedAt(java.time.Instant.now());
        userRoles.save(ur);
        record(actor, "ROLE_REVOKED", role.getId(), null, ur.getUserId(), Map.of("role", role.getCode()), null);
    }

    @Transactional(readOnly = true)
    public PageView<AssignmentView> assignments(UUID userId, boolean activeOnly, int page, int size) {
        PageRequest pr = PageRequest.of(page, size, org.springframework.data.domain.Sort.by("assignedAt").descending());
        Page<UserRole> p = userId != null ? userRoles.findByUserId(userId, pr) : activeOnly ? userRoles.findByRevokedAtIsNull(pr) : userRoles.findAll(pr);
        Map<UUID, String> codes = roles.findAll().stream().collect(Collectors.toMap(Role::getId, Role::getCode));
        return new PageView<>(p.getContent().stream().map(ur -> view(ur, codes.get(ur.getRoleId()))).toList(), page, size, p.getTotalElements());
    }

    @Transactional(readOnly = true)
    public List<UserRoleView> userRoleList(UUID userId) {
        List<UserRole> held = userRoles.findByUserIdAndRevokedAtIsNull(userId);
        Map<UUID, Role> byId = roles.findAllById(held.stream().map(UserRole::getRoleId).toList()).stream().collect(Collectors.toMap(Role::getId, r -> r));
        return held.stream().filter(u -> byId.containsKey(u.getRoleId())).map(u -> {
            Role r = byId.get(u.getRoleId());
            return new UserRoleView(u.getId(), r.getId(), r.getCode(), r.getName(), r.getStatus(), u.getAssignedBy(), u.getAssignedAt());
        }).sorted(Comparator.comparing(UserRoleView::code)).toList();
    }

    /** Adds roles (already held ones are skipped). All or nothing. */
    @Transactional
    public List<UserRoleView> addUserRoles(UUID actor, UUID userId, List<UUID> roleIds) {
        requireNotSelf(actor, userId);
        users.requireActive(userId);
        Set<UUID> held = heldRoleIds(userId);
        new LinkedHashSet<>(roleIds).stream().filter(id -> !held.contains(id)).map(this::assignableRole).toList()
                .forEach(role -> grant(actor, userId, role));
        return userRoleList(userId);
    }

    /** "Change role": the user ends up with exactly these roles. All or nothing. */
    @Transactional
    public List<UserRoleView> replaceUserRoles(UUID actor, UUID userId, List<UUID> roleIds) {
        requireNotSelf(actor, userId);
        users.requireActive(userId);
        Set<UUID> wanted = new LinkedHashSet<>(roleIds);
        Set<UUID> held = heldRoleIds(userId);
        List<Role> toAdd = wanted.stream().filter(id -> !held.contains(id)).map(this::assignableRole).toList();
        userRoles.findByUserIdAndRevokedAtIsNull(userId).stream().filter(u -> !wanted.contains(u.getRoleId())).toList()
                .forEach(u -> revoke(actor, u.getId()));
        toAdd.forEach(role -> grant(actor, userId, role));
        return userRoleList(userId);
    }

    @Transactional
    public void removeUserRole(UUID actor, UUID userId, UUID roleId) {
        UserRole ur = userRoles.findByUserIdAndRevokedAtIsNull(userId).stream().filter(u -> u.getRoleId().equals(roleId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("ASSIGNMENT_NOT_FOUND", "The user does not hold this role"));
        revoke(actor, ur.getId());
    }

    /** What the user can actually do now: active roles -> active permissions. ABAC policies may still narrow a call. */
    @Transactional(readOnly = true)
    public EffectiveAccess effectiveAccess(UUID userId) {
        List<Role> active = roles.findAllById(heldRoleIds(userId)).stream().filter(r -> "ACTIVE".equals(r.getStatus())).toList();
        Map<UUID, String> codeById = active.stream().collect(Collectors.toMap(Role::getId, Role::getCode));
        Map<UUID, List<String>> via = active.isEmpty() ? Map.of() : rolePermissions.findByRoleIdIn(codeById.keySet()).stream()
                .collect(Collectors.groupingBy(RolePermission::getPermissionId, Collectors.mapping(rp -> codeById.get(rp.getRoleId()), Collectors.toList())));
        List<EffectivePermission> list = permissions.findAllById(via.keySet()).stream().filter(p -> "ACTIVE".equals(p.getStatus()))
                .sorted(Comparator.comparing(Permission::getCode))
                .map(p -> new EffectivePermission(p.getCode(), p.getName(), p.getResource(), p.getAction(), via.get(p.getId()).stream().sorted().toList())).toList();
        return new EffectiveAccess(userId, active.stream().map(Role::getCode).sorted().toList(), list);
    }

    private Set<UUID> heldRoleIds(UUID userId) {
        return userRoles.findByUserIdAndRevokedAtIsNull(userId).stream().map(UserRole::getRoleId).collect(Collectors.toSet());
    }

    private static void requireNotSelf(UUID actor, UUID userId) {
        if (userId.equals(actor)) throw ApiException.forbidden("SELF_ASSIGNMENT", "Nobody can change their own roles");
    }

    private Role assignableRole(UUID roleId) {
        Role role = role(roleId);
        if (!"ACTIVE".equals(role.getStatus())) throw ApiException.badRequest("ROLE_INACTIVE", "Role is inactive");
        if ("SUPER_ADMIN".equals(role.getCode())) throw ApiException.forbidden("SUPER_ADMIN_NOT_ASSIGNABLE", "The SUPER_ADMIN role cannot be assigned");
        return role;
    }

    private void grant(UUID actor, UUID userId, Role role) {
        userRoles.save(new UserRole(userId, role.getId(), actor));
        record(actor, "ROLE_ASSIGNED", role.getId(), null, userId, null, Map.of("role", role.getCode()));
    }

    // ---------------------------------------------------------------- policies

    @Transactional(readOnly = true)
    public List<PolicyView> listPolicies() {
        Map<UUID, String> codes = permissions.findAll().stream().collect(Collectors.toMap(Permission::getId, Permission::getCode));
        return policies.findAll().stream().sorted(Comparator.comparing(AccessPolicy::getCode)).map(p -> view(p, codes.get(p.getPermissionId()))).toList();
    }

    @Transactional
    public PolicyView createPolicy(UUID actor, PolicyRequest r) {
        if (policies.existsByCode(r.code())) throw ApiException.conflict("POLICY_EXISTS", "Policy code already exists");
        Permission perm = permissions.findByCode(r.permissionCode()).orElseThrow(() -> ApiException.badRequest("UNKNOWN_PERMISSION", "Unknown permission"));
        AccessPolicy p = policies.save(new AccessPolicy(r.code(), perm.getId(), r.effect(), r.condition(), r.priority()));
        record(actor, "POLICY_CREATED", null, perm.getId(), null, null, Map.of("code", p.getCode(), "effect", p.getEffect(), "condition", p.getCondition()));
        return view(p, perm.getCode());
    }

    @Transactional
    public PolicyView updatePolicy(UUID actor, UUID id, PolicyUpdate u) {
        AccessPolicy p = policies.findById(id).orElseThrow(() -> ApiException.notFound("POLICY_NOT_FOUND", "Policy not found"));
        Map<String, Object> before = Map.of("effect", p.getEffect(), "condition", p.getCondition(), "priority", p.getPriority(), "status", p.getStatus());
        p.setEffect(u.effect()); p.setCondition(u.condition()); p.setPriority(u.priority());
        if (u.status() != null) p.setStatus(u.status());
        p.setVersion(p.getVersion() + 1);
        policies.save(p);
        record(actor, "POLICY_UPDATED", null, p.getPermissionId(), null, before,
                Map.of("effect", p.getEffect(), "condition", p.getCondition(), "priority", p.getPriority(), "status", p.getStatus()));
        String code = permissions.findById(p.getPermissionId()).map(Permission::getCode).orElse("");
        return view(p, code);
    }

    // ---------------------------------------------------------------- audit

    @Transactional(readOnly = true)
    public PageView<AuditView> auditLog(int page, int size) {
        Page<AuditLog> p = audit.findAllByOrderByCreatedAtDesc(PageRequest.of(page, size));
        return new PageView<>(p.getContent().stream().map(a -> new AuditView(a.getId(), a.getActorUserId(), a.getChangeType(), a.getRoleId(),
                a.getPermissionId(), a.getTargetUserId(), a.getBeforeValue(), a.getAfterValue(), a.getCreatedAt())).toList(), page, size, p.getTotalElements());
    }

    // ---------------------------------------------------------------- helpers

    private Role role(UUID id) { return roles.findById(id).orElseThrow(() -> ApiException.notFound("ROLE_NOT_FOUND", "Role not found")); }

    private void record(UUID actor, String type, UUID roleId, UUID permId, UUID target, Map<String, Object> before, Map<String, Object> after) {
        AuditLog a = new AuditLog(actor, type);
        a.setRoleId(roleId); a.setPermissionId(permId); a.setTargetUserId(target); a.setBeforeValue(before); a.setAfterValue(after);
        audit.save(a);
    }

    private RoleView view(Role r) {
        List<String> codes = rolePermissions.findByRoleId(r.getId()).stream()
                .map(rp -> permissions.findById(rp.getPermissionId()).map(Permission::getCode).orElse("")).sorted().toList();
        return view(r, codes);
    }
    private static RoleView view(Role r, List<String> codes) {
        return new RoleView(r.getId(), r.getCode(), r.getName(), r.isSystem(), r.getStatus(), codes, r.getDescription(), r.getCreatedAt(), r.getUpdatedAt(), r.getVersion());
    }
    private static PermissionView view(Permission p) {
        return new PermissionView(p.getId(), p.getCode(), p.getDescription(), p.isSuperAdminOnly(), p.getName(), p.getResource(), p.getAction(), p.getStatus(), p.isSystem(), p.getCreatedAt());
    }

    private Permission permission(UUID id) { return permissions.findById(id).orElseThrow(() -> ApiException.notFound("PERMISSION_NOT_FOUND", "Permission not found")); }

    /** A role whose permission set may be changed. */
    private Role editableRole(UUID id) {
        Role role = role(id);
        if ("SUPER_ADMIN".equals(role.getCode())) throw ApiException.forbidden("ROLE_LOCKED", "SUPER_ADMIN always holds every permission");
        if (!"ACTIVE".equals(role.getStatus())) throw ApiException.conflict("ROLE_INACTIVE", "Activate the role before changing its permissions");
        return role;
    }

    private static void requireGrantable(Permission p) {
        if (p.isSuperAdminOnly()) throw ApiException.badRequest("SUPER_ADMIN_ONLY_PERMISSION", p.getCode() + " can only be held by SUPER_ADMIN");
        if (!"ACTIVE".equals(p.getStatus())) throw ApiException.badRequest("PERMISSION_INACTIVE", p.getCode() + " is inactive");
    }

    /** Bumps the role version, so two administrators editing the same role cannot silently overwrite each other. */
    private void touch(Role role) { role.setUpdatedAt(java.time.Instant.now()); roles.save(role); }

    private static ApiException stale() { return ApiException.conflict("STALE_VERSION", "This role was changed by someone else; reload and try again"); }

    private static void describe(Permission p, String name, String resource, String action) {
        if (name != null && !name.isBlank()) p.setName(name.trim());
        if (resource != null) p.setResource(resource);
        if (action != null) p.setAction(action);
    }

    private static boolean matches(String q, String... values) {
        if (q == null || q.isBlank()) return true;
        String needle = q.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values).anyMatch(v -> v != null && v.toLowerCase(Locale.ROOT).contains(needle));
    }

    private static boolean isStatus(String wanted, String actual) { return wanted == null || wanted.isBlank() || wanted.equals(actual); }

    private static AssignmentView view(UserRole u, String roleCode) {
        return new AssignmentView(u.getId(), u.getUserId(), u.getRoleId(), roleCode, u.getAssignedBy(), u.getApprovedBy(), u.getAssignedAt(), u.getRevokedAt());
    }
    private static PolicyView view(AccessPolicy p, String permCode) {
        return new PolicyView(p.getId(), p.getCode(), permCode, p.getEffect(), p.getCondition(), p.getPriority(), p.getStatus(), p.getVersion(), p.getUpdatedAt());
    }
    @SuppressWarnings("unused") private static <T, K> Function<T, K> id(Function<T, K> f) { return f; }
}