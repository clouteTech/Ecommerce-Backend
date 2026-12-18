package com.shop.authz.api;

import com.shop.authz.api.Dtos.*;
import com.shop.authz.service.ManagementService;
import com.shop.common.security.AuthUser;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Super Admin management API (also gated at the Gateway by the /api/super-admin prefix: defence in depth). */
@RestController
@RequestMapping("/api/super-admin")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminController {

    private final ManagementService svc;
    public AdminController(ManagementService svc) { this.svc = svc; }

    @GetMapping("/roles")
    public List<RoleView> roles(@RequestParam(required = false) String q, @RequestParam(required = false) String status) { return svc.listRoles(q, status); }
    @GetMapping("/roles/{id}") public RoleView role(@PathVariable UUID id) { return svc.getRole(id); }
    @GetMapping("/roles/{id}/permissions") public List<PermissionView> rolePermissions(@PathVariable UUID id) { return svc.rolePermissionList(id); }
    @PostMapping("/roles/{id}/permissions")
    public RoleView addPermissions(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody AddPermissions r) { return svc.addRolePermissions(u.userId(), id, r.permissionIds()); }
    @DeleteMapping("/roles/{id}/permissions/{permissionId}")
    public RoleView removePermission(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @PathVariable UUID permissionId) { return svc.removeRolePermission(u.userId(), id, permissionId); }
    @PostMapping("/roles") @ResponseStatus(HttpStatus.CREATED)
    public RoleView createRole(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody RoleRequest r) { return svc.createRole(u.userId(), r); }
    @PutMapping("/roles/{id}") public RoleView updateRole(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody RoleUpdate r) { return svc.updateRole(u.userId(), id, r); }
    @DeleteMapping("/roles/{id}")
    public ResponseEntity<Void> deleteRole(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { svc.deactivateRole(u.userId(), id); return ResponseEntity.noContent().build(); }
    @PutMapping("/roles/{id}/permissions")
    public RoleView setPermissions(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody SetPermissions r) { return svc.setRolePermissions(u.userId(), id, r.permissionCodes()); }

    @GetMapping("/permissions")
    public List<PermissionView> permissions(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String resource) { return svc.listPermissions(q, status, resource); }
    @GetMapping("/permissions/{id}") public PermissionView permission(@PathVariable UUID id) { return svc.getPermission(id); }
    @GetMapping("/permissions/{id}/roles") public List<RoleView> rolesOfPermission(@PathVariable UUID id) { return svc.rolesOfPermission(id); }
    @PutMapping("/permissions/{id}/status")
    public PermissionView permissionStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusChange r) { return svc.setPermissionStatus(u.userId(), id, r.status()); }
    @PostMapping("/permissions") @ResponseStatus(HttpStatus.CREATED)
    public PermissionView createPermission(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody PermissionRequest r) { return svc.createPermission(u.userId(), r); }
    @PutMapping("/permissions/{id}")
    public PermissionView updatePermission(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody PermissionUpdate r) { return svc.updatePermission(u.userId(), id, r); }

    @GetMapping("/role-assignments")
    public PageView<AssignmentView> assignments(@RequestParam(required = false) UUID userId, @RequestParam(defaultValue = "true") boolean activeOnly,
                                                @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return svc.assignments(userId, activeOnly, Math.max(page, 0), Math.min(Math.max(size, 1), 100));
    }
    @PostMapping("/role-assignments") @ResponseStatus(HttpStatus.CREATED)
    public AssignmentView assign(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody AssignRequest r) { return svc.assign(u.userId(), r); }
    @DeleteMapping("/role-assignments/{id}")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { svc.revoke(u.userId(), id); return ResponseEntity.noContent().build(); }

    @GetMapping("/users/{userId}/roles") public List<UserRoleView> userRoles(@PathVariable UUID userId) { return svc.userRoleList(userId); }
    @PostMapping("/users/{userId}/roles")
    public List<UserRoleView> addUserRoles(@AuthenticationPrincipal AuthUser u, @PathVariable UUID userId, @Valid @RequestBody RoleIds r) { return svc.addUserRoles(u.userId(), userId, r.roleIds()); }
    @PutMapping("/users/{userId}/roles")
    public List<UserRoleView> replaceUserRoles(@AuthenticationPrincipal AuthUser u, @PathVariable UUID userId, @Valid @RequestBody RoleIds r) { return svc.replaceUserRoles(u.userId(), userId, r.roleIds()); }
    @DeleteMapping("/users/{userId}/roles/{roleId}")
    public ResponseEntity<Void> removeUserRole(@AuthenticationPrincipal AuthUser u, @PathVariable UUID userId, @PathVariable UUID roleId) { svc.removeUserRole(u.userId(), userId, roleId); return ResponseEntity.noContent().build(); }
    @GetMapping("/users/{userId}/effective-permissions") public EffectiveAccess effective(@PathVariable UUID userId) { return svc.effectiveAccess(userId); }

    @GetMapping("/policies") public List<PolicyView> policies() { return svc.listPolicies(); }
    @PostMapping("/policies") @ResponseStatus(HttpStatus.CREATED)
    public PolicyView createPolicy(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody PolicyRequest r) { return svc.createPolicy(u.userId(), r); }
    @PutMapping("/policies/{id}")
    public PolicyView updatePolicy(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody PolicyUpdate r) { return svc.updatePolicy(u.userId(), id, r); }

    @GetMapping("/permission-audit")
    public PageView<AuditView> audit(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return svc.auditLog(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
    }
}