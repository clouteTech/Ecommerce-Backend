package com.shop.authz.service;

import com.shop.authz.api.Dtos.*;
import com.shop.authz.domain.Entities.*;
import com.shop.authz.domain.repo.*;
import com.shop.common.web.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ServicesTest {
    @Mock RoleRepository roles; @Mock PermissionRepository permissions; @Mock RolePermissionRepository rolePermissions; @Mock UserRoleRepository userRoles; @Mock AccessPolicyRepository policies; @Mock AuditRepository audit;
    final UUID actor = UUID.randomUUID();

    private Role role(String code, boolean system, String status) { Role r = new Role(code, code + " name"); r.setSystem(system); r.setStatus(status); when(roles.findById(r.getId())).thenReturn(Optional.of(r)); when(roles.findByCode(code)).thenReturn(Optional.of(r)); return r; }
    private Permission perm(String code, boolean superOnly) { Permission p = new Permission(code, code + " desc", superOnly); when(permissions.findById(p.getId())).thenReturn(Optional.of(p)); when(permissions.findByCode(code)).thenReturn(Optional.of(p)); return p; }

    @Nested class Decisions {
        AuthorizationService svc;
        @BeforeEach void init() { svc = new AuthorizationService(roles, permissions, rolePermissions, userRoles, policies); }
        private void grant(Role r, Permission... ps) {
            when(rolePermissions.findByRoleIdIn(argThat(c -> c != null && c.contains(r.getId())))).thenReturn(Arrays.stream(ps).map(p -> new RolePermission(r.getId(), p.getId())).toList());
            when(permissions.findAllById(any())).thenReturn(Arrays.asList(ps));
        }
        private void rolesByIds(Role... rs) { when(roles.findAllById(any())).thenAnswer(i -> { var ids = new java.util.ArrayList<UUID>(); ((Iterable<UUID>) i.getArgument(0)).forEach(ids::add); return Arrays.stream(rs).filter(x -> ids.contains(x.getId())).toList(); }); }
        private UUID holds(Role r) { UUID u = UUID.randomUUID(); when(userRoles.findByUserIdAndRevokedAtIsNull(u)).thenReturn(List.of(new UserRole(u, r.getId(), actor))); rolesByIds(r); return u; }

        @Test void grantedPermissionWithNoPoliciesIsAllowedByRole() {
            Role r = role("ADMIN", true, "ACTIVE"); Permission p = perm("VIEW_ORDERS", false); grant(r, p); UUID u = holds(r);
            when(policies.findByPermissionIdAndStatusOrderByPriorityDesc(p.getId(), "ACTIVE")).thenReturn(List.of());
            CheckResponse c = svc.check(new CheckRequest(u, "ADMIN", "VIEW_ORDERS", null));
            assertThat(c.allowed()).isTrue(); assertThat(c.reason()).isEqualTo("ALLOWED_BY_ROLE");
        }
        @Test void permissionNotGrantedIsDenied() {
            Role r = role("ADMIN", true, "ACTIVE"); Permission other = perm("OTHER", false); grant(r, other); UUID u = holds(r);
            CheckResponse c = svc.check(new CheckRequest(u, "ADMIN", "DELETE_EVERYTHING", Map.of()));
            assertThat(c.allowed()).isFalse(); assertThat(c.reason()).isEqualTo("NOT_GRANTED"); verifyNoInteractions(policies);
        }
        @Test void inactiveRoleGrantsNothing() {
            Role r = role("ADMIN", true, "INACTIVE"); Permission p = perm("VIEW_ORDERS", false); grant(r, p); UUID u = holds(r);
            assertThat(svc.check(new CheckRequest(u, "ADMIN", "VIEW_ORDERS", null)).allowed()).isFalse();
        }
        @Test void policyConditionOnContextRestrictsAnAllowedPermission() {
            Role r = role("ADMIN", true, "ACTIVE"); Permission p = perm("VIEW_ORDERS", false); grant(r, p); UUID u = holds(r);
            AccessPolicy ap = new AccessPolicy("READ_ONLY", p.getId(), "ALLOW", Map.of("subject.userType", "ADMIN", "request.method", List.of("GET")), 10);
            when(policies.findByPermissionIdAndStatusOrderByPriorityDesc(p.getId(), "ACTIVE")).thenReturn(List.of(ap));
            assertThat(svc.check(new CheckRequest(u, "ADMIN", "VIEW_ORDERS", Map.of("request.method", "GET"))).allowed()).isTrue();
            CheckResponse denied = svc.check(new CheckRequest(u, "ADMIN", "VIEW_ORDERS", Map.of("request.method", "DELETE")));
            assertThat(denied.allowed()).isFalse(); assertThat(denied.reason()).isEqualTo("POLICY_RESTRICTION");
        }
        @Test void callerCannotSpoofSubjectAttributesThroughContext() {
            Role r = role("ADMIN", true, "ACTIVE"); Permission p = perm("MANAGE_USERS", false); grant(r, p); UUID u = holds(r);
            AccessPolicy deny = new AccessPolicy("NO_ADMINS", p.getId(), "DENY", Map.of("subject.userType", "ADMIN"), 1);
            when(policies.findByPermissionIdAndStatusOrderByPriorityDesc(p.getId(), "ACTIVE")).thenReturn(List.of(deny));
            CheckResponse c = svc.check(new CheckRequest(u, "ADMIN", "MANAGE_USERS", Map.of("subject.userType", "CUSTOMER")));
            assertThat(c.allowed()).isFalse(); assertThat(c.policy()).isEqualTo("NO_ADMINS");
        }
        @Test void unknownPermissionRowMeansNoPoliciesAreConsulted() {
            Role r = role("ADMIN", true, "ACTIVE"); Permission p = new Permission("GHOST", "d", false); grant(r, p); UUID u = holds(r);
            when(permissions.findByCode("GHOST")).thenReturn(Optional.empty());
            assertThat(svc.check(new CheckRequest(u, "ADMIN", "GHOST", null)).allowed()).isTrue(); verifyNoInteractions(policies);
        }
        @Test void myAccessAssignsDefaultRoleToFirstTimeCustomer() {
            Role cust = role("CUSTOMER", true, "ACTIVE"); Permission p = perm("PLACE_ORDER", false); grant(cust, p);
            UUID u = UUID.randomUUID(); rolesByIds(cust);
            when(userRoles.findByUserIdAndRevokedAtIsNull(u)).thenReturn(List.of(new UserRole(u, cust.getId(), new UUID(0, 0))));
            MyAccess a = svc.myAccess(u, "CUSTOMER");
            ArgumentCaptor<UserRole> c = ArgumentCaptor.forClass(UserRole.class); verify(userRoles).save(c.capture());
            assertThat(c.getValue().getAssignedBy()).isEqualTo(new UUID(0, 0)); assertThat(a.roles()).containsExactly("CUSTOMER"); assertThat(a.permissions()).containsExactly("PLACE_ORDER");
        }
        @Test void adminTypeIsNeverAutoGrantedARole() {
            UUID u = UUID.randomUUID(); when(userRoles.findByUserIdAndRevokedAtIsNull(u)).thenReturn(List.of()); rolesByIds();
            MyAccess a = svc.myAccess(u, "ADMIN");
            assertThat(a.roles()).isEmpty(); assertThat(a.permissions()).isEmpty(); verify(userRoles, never()).save(any()); verify(roles, never()).findByCode(any());
        }
        @Test void inactiveDefaultRoleIsNotAutoAssigned() {
            Role cust = role("SELLER", true, "INACTIVE"); UUID u = UUID.randomUUID(); when(userRoles.findByUserIdAndRevokedAtIsNull(u)).thenReturn(List.of()); rolesByIds();
            svc.myAccess(u, "SELLER"); verify(userRoles, never()).save(any());
        }
        @Test void checkForFirstTimeSellerBootstrapsDefaultRoleThenEvaluates() {
            Role seller = role("SELLER", true, "ACTIVE"); Permission p = perm("MANAGE_OWN_ORDERS", false); grant(seller, p); rolesByIds(seller);
            UUID u = UUID.randomUUID(); when(userRoles.findByUserIdAndRevokedAtIsNull(u)).thenReturn(List.of(new UserRole(u, seller.getId(), actor)));
            assertThat(svc.check(new CheckRequest(u, "SELLER", "MANAGE_OWN_ORDERS", null)).allowed()).isTrue(); verify(userRoles).save(any());
        }
    }

    @Nested class Management {
        ManagementService svc;
        @BeforeEach void init() { svc = new ManagementService(roles, permissions, rolePermissions, userRoles, policies, audit, org.mockito.Mockito.mock(UserDirectory.class)); when(roles.save(any())).thenAnswer(i -> i.getArgument(0)); when(userRoles.save(any())).thenAnswer(i -> i.getArgument(0)); when(permissions.save(any())).thenAnswer(i -> i.getArgument(0)); when(policies.save(any())).thenAnswer(i -> i.getArgument(0)); }
        private ApiException thrown(Runnable r) { return catchThrowableOfType(ApiException.class, r::run); }
        private void audited(String type) { verify(audit).save(argThat(a -> type.equals(a.getChangeType()) && actor.equals(a.getActorUserId()))); }

        @Test void createRoleRejectsDuplicateCode() { when(roles.existsByCode("OPS")).thenReturn(true); ApiException e = thrown(() -> svc.createRole(actor, new RoleRequest("OPS", "Ops"))); assertThat(e.code()).isEqualTo("ROLE_EXISTS"); assertThat(e.status().value()).isEqualTo(409); verify(roles, never()).save(any()); }
        @Test void createRoleSavesNonSystemActiveRoleAndAudits() { RoleView v = svc.createRole(actor, new RoleRequest("OPS", "Ops")); assertThat(v.system()).isFalse(); assertThat(v.status()).isEqualTo("ACTIVE"); audited("ROLE_CREATED"); }
        @Test void superAdminRoleCannotBeEdited() { Role sa = role("SUPER_ADMIN", true, "ACTIVE"); assertThat(thrown(() -> svc.updateRole(actor, sa.getId(), new RoleUpdate("x", null))).code()).isEqualTo("ROLE_LOCKED"); verify(roles, never()).save(any()); }
        @Test void systemRoleCannotBeDeactivatedViaUpdate() { Role r = role("ADMIN", true, "ACTIVE"); assertThat(thrown(() -> svc.updateRole(actor, r.getId(), new RoleUpdate("n", "INACTIVE"))).code()).isEqualTo("SYSTEM_ROLE"); }
        @Test void customRoleCanBeRenamedAndDeactivated() { Role r = role("OPS", false, "ACTIVE"); RoleView v = svc.updateRole(actor, r.getId(), new RoleUpdate("Renamed", "INACTIVE")); assertThat(v.name()).isEqualTo("Renamed"); assertThat(v.status()).isEqualTo("INACTIVE"); audited("ROLE_UPDATED"); }
        @Test void updateWithoutStatusKeepsExistingStatus() { Role r = role("OPS", false, "INACTIVE"); assertThat(svc.updateRole(actor, r.getId(), new RoleUpdate("N", null)).status()).isEqualTo("INACTIVE"); }
        @Test void updateUnknownRoleIs404() { ApiException e = thrown(() -> svc.updateRole(actor, UUID.randomUUID(), new RoleUpdate("n", null))); assertThat(e.status().value()).isEqualTo(404); assertThat(e.code()).isEqualTo("ROLE_NOT_FOUND"); }
        @Test void systemRoleCannotBeDeleted() { Role r = role("CUSTOMER", true, "ACTIVE"); assertThat(thrown(() -> svc.deactivateRole(actor, r.getId())).code()).isEqualTo("SYSTEM_ROLE"); }
        @Test void roleInUseCannotBeDeleted() { Role r = role("OPS", false, "ACTIVE"); when(userRoles.countByRoleIdAndRevokedAtIsNull(r.getId())).thenReturn(2L); assertThat(thrown(() -> svc.deactivateRole(actor, r.getId())).code()).isEqualTo("ROLE_IN_USE"); assertThat(r.getStatus()).isEqualTo("ACTIVE"); }
        @Test void unusedCustomRoleIsDeactivatedNotDeleted() { Role r = role("OPS", false, "ACTIVE"); svc.deactivateRole(actor, r.getId()); assertThat(r.getStatus()).isEqualTo("INACTIVE"); verify(roles, never()).delete(any()); audited("ROLE_DEACTIVATED"); }

        @Test void setPermissionsReplacesTheSetAndAudits() {
            Role r = role("OPS", false, "ACTIVE"); Permission a = perm("A_PERM", false), b = perm("B_PERM", false);
            when(permissions.findByCodeIn(any())).thenReturn(List.of(a, b));
            svc.setRolePermissions(actor, r.getId(), List.of("B_PERM", "A_PERM"));
            InOrder_(r, a, b); audited("ROLE_PERMISSIONS_SET");
        }
        private void InOrder_(Role r, Permission a, Permission b) { var io = inOrder(rolePermissions); io.verify(rolePermissions).deleteByRoleId(r.getId()); io.verify(rolePermissions).flush(); io.verify(rolePermissions, times(2)).save(any()); }
        @Test void setPermissionsRejectsUnknownCodesAndNamesThem() {
            Role r = role("OPS", false, "ACTIVE"); Permission a = perm("A_PERM", false); when(permissions.findByCodeIn(any())).thenReturn(List.of(a));
            ApiException e = thrown(() -> svc.setRolePermissions(actor, r.getId(), List.of("A_PERM", "NOPE")));
            assertThat(e.code()).isEqualTo("UNKNOWN_PERMISSION"); assertThat(e.getMessage()).contains("NOPE").doesNotContain("A_PERM"); verify(rolePermissions, never()).deleteByRoleId(any());
        }
        @Test void setPermissionsRefusesSuperAdminOnlyPermissionForOrdinaryRoles() {
            Role r = role("OPS", false, "ACTIVE"); Permission p = perm("MANAGE_ROLES", true); when(permissions.findByCodeIn(any())).thenReturn(List.of(p));
            assertThat(thrown(() -> svc.setRolePermissions(actor, r.getId(), List.of("MANAGE_ROLES"))).code()).isEqualTo("SUPER_ADMIN_ONLY_PERMISSION"); verify(rolePermissions, never()).deleteByRoleId(any());
        }
        @Test void superAdminPermissionsAreLocked() { Role sa = role("SUPER_ADMIN", true, "ACTIVE"); assertThat(thrown(() -> svc.setRolePermissions(actor, sa.getId(), List.of())).code()).isEqualTo("ROLE_LOCKED"); }
        @Test void emptyPermissionListClearsTheRole() { Role r = role("OPS", false, "ACTIVE"); when(permissions.findByCodeIn(any())).thenReturn(List.of()); svc.setRolePermissions(actor, r.getId(), List.of()); verify(rolePermissions).deleteByRoleId(r.getId()); verify(rolePermissions, never()).save(any()); }

        @Test void createPermissionRejectsDuplicates() { when(permissions.existsByCode("X_PERM")).thenReturn(true); assertThat(thrown(() -> svc.createPermission(actor, new PermissionRequest("X_PERM", "d", false))).code()).isEqualTo("PERMISSION_EXISTS"); }
        @Test void newPermissionIsAutomaticallyGrantedToSuperAdmin() {
            Role sa = role("SUPER_ADMIN", true, "ACTIVE"); PermissionView v = svc.createPermission(actor, new PermissionRequest("NEW_PERM", "d", true));
            assertThat(v.superAdminOnly()).isTrue(); verify(rolePermissions).save(argThat(rp -> rp.getRoleId().equals(sa.getId()))); audited("PERMISSION_CREATED");
        }
        @Test void updatePermissionOnlyChangesDescription() { Permission p = perm("P_ONE", true); PermissionView v = svc.updatePermission(actor, p.getId(), new PermissionUpdate("new")); assertThat(v.description()).isEqualTo("new"); assertThat(v.code()).isEqualTo("P_ONE"); assertThat(v.superAdminOnly()).isTrue(); }
        @Test void updateUnknownPermissionIs404() { assertThat(thrown(() -> svc.updatePermission(actor, UUID.randomUUID(), new PermissionUpdate("x"))).status().value()).isEqualTo(404); }

        @Test void nobodyCanAssignARoleToThemselves() { Role r = role("ADMIN", true, "ACTIVE"); assertThat(thrown(() -> svc.assign(actor, new AssignRequest(actor, r.getId()))).code()).isEqualTo("SELF_ASSIGNMENT"); verify(userRoles, never()).save(any()); }
        @Test void inactiveRoleCannotBeAssigned() { Role r = role("OPS", false, "INACTIVE"); assertThat(thrown(() -> svc.assign(actor, new AssignRequest(UUID.randomUUID(), r.getId()))).code()).isEqualTo("ROLE_INACTIVE"); }
        @Test void superAdminCannotBeAssigned() { Role r = role("SUPER_ADMIN", true, "ACTIVE"); assertThat(thrown(() -> svc.assign(actor, new AssignRequest(UUID.randomUUID(), r.getId()))).code()).isEqualTo("SUPER_ADMIN_NOT_ASSIGNABLE"); }
        @Test void duplicateAssignmentIsConflict() { Role r = role("ADMIN", true, "ACTIVE"); UUID u = UUID.randomUUID(); when(userRoles.existsByUserIdAndRoleIdAndRevokedAtIsNull(u, r.getId())).thenReturn(true); ApiException e = thrown(() -> svc.assign(actor, new AssignRequest(u, r.getId()))); assertThat(e.code()).isEqualTo("ALREADY_ASSIGNED"); assertThat(e.status().value()).isEqualTo(409); }
        @Test void validAssignmentRecordsWhoAssignedAndAudits() { Role r = role("ADMIN", true, "ACTIVE"); UUID u = UUID.randomUUID(); AssignmentView v = svc.assign(actor, new AssignRequest(u, r.getId())); assertThat(v.assignedBy()).isEqualTo(actor); assertThat(v.roleCode()).isEqualTo("ADMIN"); assertThat(v.userId()).isEqualTo(u); audited("ROLE_ASSIGNED"); }

        @Test void assignByCodeIsIdempotent() {
            Role r = role("ADMIN", true, "ACTIVE"); UUID u = UUID.randomUUID(); UserRole existing = new UserRole(u, r.getId(), actor); when(userRoles.findByUserIdAndRevokedAtIsNull(u)).thenReturn(List.of(existing));
            assertThat(svc.assignByCode(actor, u, "ADMIN").id()).isEqualTo(existing.getId()); verify(userRoles, never()).save(any()); verifyNoInteractions(audit);
        }
        @Test void assignByCodeUnknownRoleSuperAdminAndSelfAreRejected() {
            assertThat(thrown(() -> svc.assignByCode(actor, UUID.randomUUID(), "NOPE")).status().value()).isEqualTo(404);
            role("SUPER_ADMIN", true, "ACTIVE"); assertThat(thrown(() -> svc.assignByCode(actor, UUID.randomUUID(), "SUPER_ADMIN")).code()).isEqualTo("SUPER_ADMIN_NOT_ASSIGNABLE");
            role("ADMIN", true, "ACTIVE"); assertThat(thrown(() -> svc.assignByCode(actor, actor, "ADMIN")).code()).isEqualTo("SELF_ASSIGNMENT");
        }
        @Test void assignByCodeCreatesNewAssignment() { role("ADMIN", true, "ACTIVE"); UUID u = UUID.randomUUID(); when(userRoles.findByUserIdAndRevokedAtIsNull(u)).thenReturn(List.of()); assertThat(svc.assignByCode(actor, u, "ADMIN").userId()).isEqualTo(u); audited("ROLE_ASSIGNED"); }

        @Test void revokeSetsRevokedAtAndAudits() { Role r = role("ADMIN", true, "ACTIVE"); UserRole ur = new UserRole(UUID.randomUUID(), r.getId(), actor); when(userRoles.findById(ur.getId())).thenReturn(Optional.of(ur)); svc.revoke(actor, ur.getId()); assertThat(ur.getRevokedAt()).isNotNull(); audited("ROLE_REVOKED"); }
        @Test void revokeRejectsUnknownAlreadyRevokedSelfAndSuperAdmin() {
            assertThat(thrown(() -> svc.revoke(actor, UUID.randomUUID())).code()).isEqualTo("ASSIGNMENT_NOT_FOUND");
            Role r = role("ADMIN", true, "ACTIVE"); UserRole done = new UserRole(UUID.randomUUID(), r.getId(), actor); done.setRevokedAt(java.time.Instant.now()); when(userRoles.findById(done.getId())).thenReturn(Optional.of(done));
            assertThat(thrown(() -> svc.revoke(actor, done.getId())).code()).isEqualTo("ALREADY_REVOKED");
            UserRole mine = new UserRole(actor, r.getId(), UUID.randomUUID()); when(userRoles.findById(mine.getId())).thenReturn(Optional.of(mine));
            assertThat(thrown(() -> svc.revoke(actor, mine.getId())).code()).isEqualTo("SELF_REVOCATION");
            Role sa = role("SUPER_ADMIN", true, "ACTIVE"); UserRole saAssign = new UserRole(UUID.randomUUID(), sa.getId(), actor); when(userRoles.findById(saAssign.getId())).thenReturn(Optional.of(saAssign));
            assertThat(thrown(() -> svc.revoke(actor, saAssign.getId())).code()).isEqualTo("SUPER_ADMIN_LOCKED"); assertThat(saAssign.getRevokedAt()).isNull();
        }
        @Test void assignmentsPickTheRightQueryAndReportPaging() {
            Role r = role("ADMIN", true, "ACTIVE"); when(roles.findAll()).thenReturn(List.of(r)); UUID u = UUID.randomUUID(); UserRole ur = new UserRole(u, r.getId(), actor);
            when(userRoles.findByUserId(eq(u), any())).thenReturn(new PageImpl<>(List.of(ur), PageRequest.of(0, 5), 1)); when(userRoles.findByRevokedAtIsNull(any())).thenReturn(new PageImpl<>(List.of())); when(userRoles.findAll(any(org.springframework.data.domain.Pageable.class))).thenReturn(new PageImpl<>(List.of(ur, ur), PageRequest.of(1, 2), 4));
            assertThat(svc.assignments(u, true, 0, 5).items()).singleElement().satisfies(v -> assertThat(v.roleCode()).isEqualTo("ADMIN"));
            assertThat(svc.assignments(null, true, 0, 5).items()).isEmpty(); verify(userRoles).findByRevokedAtIsNull(any());
            PageView<AssignmentView> all = svc.assignments(null, false, 1, 2); assertThat(all.total()).isEqualTo(4); assertThat(all.page()).isEqualTo(1); assertThat(all.size()).isEqualTo(2);
        }

        @Test void createPolicyRejectsDuplicateAndUnknownPermission() {
            when(policies.existsByCode("DUP_POLICY")).thenReturn(true); assertThat(thrown(() -> svc.createPolicy(actor, new PolicyRequest("DUP_POLICY", "X", "ALLOW", Map.of("a", "b"), 1))).code()).isEqualTo("POLICY_EXISTS");
            assertThat(thrown(() -> svc.createPolicy(actor, new PolicyRequest("NEW_POLICY", "MISSING", "ALLOW", Map.of("a", "b"), 1))).code()).isEqualTo("UNKNOWN_PERMISSION");
        }
        @Test void createPolicyLinksToPermissionAndAudits() { Permission p = perm("VIEW_ORDERS", false); PolicyView v = svc.createPolicy(actor, new PolicyRequest("NEW_POLICY", "VIEW_ORDERS", "DENY", Map.of("a", "b"), 5)); assertThat(v.permissionCode()).isEqualTo("VIEW_ORDERS"); assertThat(v.effect()).isEqualTo("DENY"); assertThat(v.priority()).isEqualTo(5); audited("POLICY_CREATED"); assertThat(p).isNotNull(); }
        @Test void updatePolicyBumpsVersionAndKeepsStatusWhenNotProvided() {
            Permission p = perm("VIEW_ORDERS", false); AccessPolicy ap = new AccessPolicy("POL_X", p.getId(), "ALLOW", Map.of("a", "b"), 1); when(policies.findById(ap.getId())).thenReturn(Optional.of(ap));
            PolicyView v = svc.updatePolicy(actor, ap.getId(), new PolicyUpdate("DENY", Map.of("c", "d"), 9, null));
            assertThat(v.version()).isEqualTo(2); assertThat(v.effect()).isEqualTo("DENY"); assertThat(v.status()).isEqualTo("ACTIVE"); assertThat(v.condition()).containsEntry("c", "d"); audited("POLICY_UPDATED");
            assertThat(svc.updatePolicy(actor, ap.getId(), new PolicyUpdate("ALLOW", Map.of("c", "d"), 9, "INACTIVE")).status()).isEqualTo("INACTIVE");
        }
        @Test void updateUnknownPolicyIs404() { assertThat(thrown(() -> svc.updatePolicy(actor, UUID.randomUUID(), new PolicyUpdate("ALLOW", Map.of("a", "b"), 1, null))).code()).isEqualTo("POLICY_NOT_FOUND"); }

        @Test void listRolesShowsSystemRolesFirstThenAlphabeticalWithSortedPermissions() {
            Role sys = role("ZED", true, "ACTIVE"), c1 = role("BETA", false, "ACTIVE"), c2 = role("ALPHA", false, "ACTIVE"); Permission pa = perm("P_A", false), pb = perm("P_B", false);
            when(roles.findAll()).thenReturn(List.of(c1, sys, c2)); when(permissions.findAll()).thenReturn(List.of(pa, pb));
            when(rolePermissions.findAll()).thenReturn(List.of(new RolePermission(sys.getId(), pb.getId()), new RolePermission(sys.getId(), pa.getId())));
            List<RoleView> v = svc.listRoles();
            assertThat(v).extracting(RoleView::code).containsExactly("ZED", "ALPHA", "BETA"); assertThat(v.get(0).permissions()).containsExactly("P_A", "P_B"); assertThat(v.get(1).permissions()).isEmpty();
        }
        @Test void listPermissionsAreSortedByCode() { when(permissions.findAll()).thenReturn(List.of(new Permission("B_B", "d", false), new Permission("A_A", "d", false))); assertThat(svc.listPermissions()).extracting(PermissionView::code).containsExactly("A_A", "B_B"); }
        @Test void auditLogIsNewestFirstAndPaged() {
            AuditLog a = new AuditLog(actor, "ROLE_CREATED"); when(audit.findAllByOrderByCreatedAtDesc(PageRequest.of(2, 10))).thenReturn(new PageImpl<>(List.of(a), PageRequest.of(2, 10), 21));
            PageView<AuditView> v = svc.auditLog(2, 10); assertThat(v.total()).isEqualTo(21); assertThat(v.items()).singleElement().satisfies(x -> assertThat(x.changeType()).isEqualTo("ROLE_CREATED"));
        }
    }
}
