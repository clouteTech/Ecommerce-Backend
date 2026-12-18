package com.shop.authz.repo;

import com.shop.authz.api.Dtos.*;
import com.shop.authz.domain.repo.*;
import com.shop.authz.service.AuthorizationService;
import com.shop.authz.service.ManagementService;
import com.shop.authz.service.UserDirectory;
import com.shop.common.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doThrow;

/** The RBAC workflow on a real PostgreSQL with the shipped migrations. Each test is rolled back. Needs Docker. */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@Import({AuthorizationService.class, ManagementService.class})
class RbacEndToEndPostgresTest {

    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:18-alpine");

    @DynamicPropertySource static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
    }

    @Autowired ManagementService mgmt;
    @Autowired AuthorizationService authz;
    @Autowired PermissionRepository permissions;
    @MockitoBean UserDirectory users;

    private final UUID superAdmin = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private boolean allowed(UUID user, String userType, String permission) {
        return authz.check(new CheckRequest(user, userType, permission, null)).allowed();
    }

    private UUID permissionId(String code) { return permissions.findByCode(code).orElseThrow().getId(); }

    private static String codeOf(Throwable t) { return ((ApiException) t).code(); }

    @Test void productManagerScenario() {
        UUID john = UUID.randomUUID();
        RoleView role = mgmt.createRole(superAdmin, new RoleRequest("PRODUCT_MANAGER", "Product Manager", "Manages product operations"));
        PermissionView export = mgmt.createPermission(superAdmin, new PermissionRequest("PRODUCT_EXPORT", "Allows product export", false, "Export Products", "PRODUCT", "EXPORT"));
        mgmt.addRolePermissions(superAdmin, role.id(), List.of(permissionId("PRODUCT_VIEW"), permissionId("PRODUCT_CREATE"), permissionId("PRODUCT_UPDATE"), export.id()));
        mgmt.addUserRoles(superAdmin, john, List.of(role.id()));

        assertThat(mgmt.effectiveAccess(john).permissions()).extracting(EffectivePermission::code)
                .containsExactly("PRODUCT_CREATE", "PRODUCT_EXPORT", "PRODUCT_UPDATE", "PRODUCT_VIEW");
        for (String p : List.of("PRODUCT_VIEW", "PRODUCT_CREATE", "PRODUCT_UPDATE", "PRODUCT_EXPORT")) assertThat(allowed(john, "ADMIN", p)).as(p).isTrue();
        assertThat(allowed(john, "ADMIN", "PRODUCT_DELETE")).isFalse();

        mgmt.removeRolePermission(superAdmin, role.id(), export.id());
        assertThat(allowed(john, "ADMIN", "PRODUCT_EXPORT")).as("takes effect on the very next check").isFalse();
        assertThat(allowed(john, "ADMIN", "PRODUCT_VIEW")).isTrue();

        mgmt.removeUserRole(superAdmin, john, role.id());
        assertThat(allowed(john, "ADMIN", "PRODUCT_VIEW")).isFalse();
    }

    @Test void revokedDefaultRoleStaysRevoked() {
        UUID customer = UUID.randomUUID();
        assertThat(allowed(customer, "CUSTOMER", "PLACE_ORDER")).isTrue();
        UUID defaultRole = mgmt.userRoleList(customer).get(0).roleId();
        mgmt.removeUserRole(superAdmin, customer, defaultRole);
        assertThat(allowed(customer, "CUSTOMER", "PLACE_ORDER")).isFalse();
        assertThat(authz.myAccess(customer, "CUSTOMER").roles()).isEmpty();
    }

    @Test void customRoleDoesNotPreventTheDefaultRole() {
        UUID customer = UUID.randomUUID();
        RoleView vip = mgmt.createRole(superAdmin, new RoleRequest("VIP_CUSTOMER", "VIP"));
        mgmt.addUserRoles(superAdmin, customer, List.of(vip.id()));
        assertThat(allowed(customer, "CUSTOMER", "PLACE_ORDER")).isTrue();
        assertThat(mgmt.userRoleList(customer)).extracting(UserRoleView::code).containsExactly("CUSTOMER", "VIP_CUSTOMER");
    }

    @Test void inactivePermissionGrantsNothingAndCannotBeAssigned() {
        UUID john = UUID.randomUUID();
        RoleView role = mgmt.createRole(superAdmin, new RoleRequest("EXPORTER", "Exporter"));
        PermissionView export = mgmt.createPermission(superAdmin, new PermissionRequest("PRODUCT_EXPORT", "export", false));
        mgmt.addRolePermissions(superAdmin, role.id(), List.of(export.id()));
        mgmt.addUserRoles(superAdmin, john, List.of(role.id()));
        mgmt.setPermissionStatus(superAdmin, export.id(), "INACTIVE");
        assertThat(allowed(john, "ADMIN", "PRODUCT_EXPORT")).isFalse();
        RoleView other = mgmt.createRole(superAdmin, new RoleRequest("OTHER_ROLE", "Other"));
        assertThatThrownBy(() -> mgmt.addRolePermissions(superAdmin, other.id(), List.of(export.id()))).satisfies(t -> assertThat(codeOf(t)).isEqualTo("PERMISSION_INACTIVE"));
        assertThatThrownBy(() -> mgmt.setPermissionStatus(superAdmin, permissionId("PRODUCT_VIEW"), "INACTIVE")).satisfies(t -> assertThat(codeOf(t)).isEqualTo("SYSTEM_PERMISSION"));
    }

    @Test void guardsAgainstEscalationDuplicatesAndStaleUpdates() {
        UUID someone = UUID.randomUUID();
        RoleView role = mgmt.createRole(superAdmin, new RoleRequest("GUARDED", "Guarded"));
        assertThatThrownBy(() -> mgmt.createRole(superAdmin, new RoleRequest("GUARDED", "again"))).satisfies(t -> assertThat(codeOf(t)).isEqualTo("ROLE_EXISTS"));
        assertThatThrownBy(() -> mgmt.addRolePermissions(superAdmin, role.id(), List.of(permissionId("MANAGE_ROLES")))).satisfies(t -> assertThat(codeOf(t)).isEqualTo("SUPER_ADMIN_ONLY_PERMISSION"));
        assertThatThrownBy(() -> mgmt.addUserRoles(someone, someone, List.of(role.id()))).satisfies(t -> assertThat(codeOf(t)).isEqualTo("SELF_ASSIGNMENT"));
        UUID superRole = mgmt.listRoles("SUPER_ADMIN", null).get(0).id();
        assertThatThrownBy(() -> mgmt.addUserRoles(superAdmin, someone, List.of(superRole))).satisfies(t -> assertThat(codeOf(t)).isEqualTo("SUPER_ADMIN_NOT_ASSIGNABLE"));
        assertThatThrownBy(() -> mgmt.updateRole(superAdmin, role.id(), new RoleUpdate("x", null, null, 999))).satisfies(t -> assertThat(codeOf(t)).isEqualTo("STALE_VERSION"));
        mgmt.addUserRoles(superAdmin, someone, List.of(role.id()));
        assertThatThrownBy(() -> mgmt.deactivateRole(superAdmin, role.id())).satisfies(t -> assertThat(codeOf(t)).isEqualTo("ROLE_IN_USE"));
    }

    @Test void inactiveUserCannotReceiveARole() {
        UUID suspended = UUID.randomUUID();
        RoleView role = mgmt.createRole(superAdmin, new RoleRequest("ANY_ROLE", "Any"));
        doThrow(ApiException.conflict("USER_INACTIVE", "inactive")).when(users).requireActive(suspended);
        assertThatThrownBy(() -> mgmt.addUserRoles(superAdmin, suspended, List.of(role.id()))).satisfies(t -> assertThat(codeOf(t)).isEqualTo("USER_INACTIVE"));
    }
}
