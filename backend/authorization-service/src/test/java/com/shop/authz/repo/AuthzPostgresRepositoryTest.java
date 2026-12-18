package com.shop.authz.repo;

import com.shop.authz.domain.Entities.*;
import com.shop.authz.domain.repo.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/**
 * Real PostgreSQL (Testcontainers) with the shipped Flyway migrations; Hibernate runs in 'validate' mode, so entity/schema drift fails here.
 * Requires a Docker daemon (skipped, not passed, without one).
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
class AuthzPostgresRepositoryTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r) { r.add("spring.datasource.url", PG::getJdbcUrl); r.add("spring.datasource.username", PG::getUsername); r.add("spring.datasource.password", PG::getPassword); }

    @Autowired RoleRepository roles; @Autowired PermissionRepository permissions; @Autowired RolePermissionRepository rolePermissions; @Autowired UserRoleRepository userRoles;
    @Autowired AccessPolicyRepository policies; @Autowired AuditRepository audit;

    @Test void migrationsSeedTheSystemRolesAndSuperAdminHoldsEveryPermission() {
        assertThat(roles.findByCode("SUPER_ADMIN")).get().satisfies(r -> assertThat(r.isSystem()).isTrue());
        assertThat(roles.findByCode("CUSTOMER")).isPresent(); assertThat(roles.findByCode("SELLER")).isPresent(); assertThat(roles.findByCode("ADMIN")).isPresent();
        UUID sa = roles.findByCode("SUPER_ADMIN").orElseThrow().getId();
        long all = permissions.count(); assertThat(all).isGreaterThan(0);
        assertThat(rolePermissions.findByRoleId(sa)).hasSize((int) all);
    }
    @Test void duplicateRoleCodeViolatesUniqueConstraint() {
        roles.saveAndFlush(new Role("DUP_ROLE", "a"));
        assertThatThrownBy(() -> roles.saveAndFlush(new Role("DUP_ROLE", "b"))).isInstanceOf(DataIntegrityViolationException.class);
    }
    @Test void duplicatePermissionCodeViolatesUniqueConstraint() {
        permissions.saveAndFlush(new Permission("DUP_PERM", "a", false));
        assertThat(permissions.existsByCode("DUP_PERM")).isTrue(); assertThat(permissions.existsByCode("NOPE_PERM")).isFalse();
        assertThatThrownBy(() -> permissions.saveAndFlush(new Permission("DUP_PERM", "b", false))).isInstanceOf(DataIntegrityViolationException.class);
    }
    @Test void findByCodeInReturnsOnlyKnownCodes() {
        permissions.saveAndFlush(new Permission("IN_ONE", "a", false)); permissions.saveAndFlush(new Permission("IN_TWO", "a", false));
        assertThat(permissions.findByCodeIn(List.of("IN_ONE", "IN_TWO", "IN_MISSING"))).extracting(Permission::getCode).containsExactlyInAnyOrder("IN_ONE", "IN_TWO");
        assertThat(permissions.findByCodeIn(List.of())).isEmpty();
    }
    @Test void jsonbConditionRoundTripsAndPoliciesAreOrderedByPriorityDescending() {
        Permission p = permissions.saveAndFlush(new Permission("POL_PERM", "d", false));
        policies.saveAndFlush(new AccessPolicy("POL_LOW", p.getId(), "ALLOW", Map.of("subject.userType", "ADMIN", "methods", List.of("GET")), 1));
        policies.saveAndFlush(new AccessPolicy("POL_HIGH", p.getId(), "DENY", Map.of("target.userType", Map.of("in", List.of("ADMIN"))), 50));
        AccessPolicy off = new AccessPolicy("POL_OFF", p.getId(), "DENY", Map.of("x", "y"), 99); off.setStatus("INACTIVE"); policies.saveAndFlush(off);
        List<AccessPolicy> found = policies.findByPermissionIdAndStatusOrderByPriorityDesc(p.getId(), "ACTIVE");
        assertThat(found).extracting(AccessPolicy::getCode).containsExactly("POL_HIGH", "POL_LOW");
        assertThat(found.get(1).getCondition()).containsEntry("subject.userType", "ADMIN").containsEntry("methods", List.of("GET"));
        assertThat(policies.existsByCode("POL_LOW")).isTrue();
    }
    @Test void userRoleQueriesIgnoreRevokedAssignments() {
        Role r = roles.saveAndFlush(new Role("UR_ROLE", "r")); UUID u = UUID.randomUUID();
        UserRole active = userRoles.saveAndFlush(new UserRole(u, r.getId(), UUID.randomUUID()));
        UserRole revoked = new UserRole(u, roles.saveAndFlush(new Role("UR_ROLE2", "r2")).getId(), UUID.randomUUID()); revoked.setRevokedAt(java.time.Instant.now()); userRoles.saveAndFlush(revoked);
        assertThat(userRoles.findByUserIdAndRevokedAtIsNull(u)).extracting(UserRole::getId).containsExactly(active.getId());
        assertThat(userRoles.existsByUserIdAndRoleIdAndRevokedAtIsNull(u, r.getId())).isTrue(); assertThat(userRoles.existsByUserIdAndRoleIdAndRevokedAtIsNull(u, revoked.getRoleId())).isFalse();
        assertThat(userRoles.countByRoleIdAndRevokedAtIsNull(r.getId())).isEqualTo(1);
        assertThat(userRoles.findByUserId(u, PageRequest.of(0, 1)).getTotalElements()).isEqualTo(2);
        assertThat(userRoles.findByRevokedAtIsNull(PageRequest.of(0, 50)).getContent()).extracting(UserRole::getId).contains(active.getId()).doesNotContain(revoked.getId());
    }
    @Test void auditLogIsNewestFirstAndStoresJsonbBeforeAfter() throws Exception {
        UUID actor = UUID.randomUUID(); AuditLog a = new AuditLog(actor, "ROLE_CREATED"); a.setAfterValue(Map.of("code", "X")); audit.saveAndFlush(a); Thread.sleep(5);
        AuditLog b = new AuditLog(actor, "ROLE_UPDATED"); b.setBeforeValue(Map.of("name", "old")); audit.saveAndFlush(b);
        var page = audit.findAllByOrderByCreatedAtDesc(PageRequest.of(0, 500));
        List<AuditLog> mine = page.getContent().stream().filter(x -> actor.equals(x.getActorUserId())).toList();
        assertThat(mine).extracting(AuditLog::getChangeType).containsExactly("ROLE_UPDATED", "ROLE_CREATED"); assertThat(mine.get(1).getAfterValue()).containsEntry("code", "X");
    }
}
