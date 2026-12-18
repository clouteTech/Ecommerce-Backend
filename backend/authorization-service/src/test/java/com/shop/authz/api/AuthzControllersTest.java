package com.shop.authz.api;

import com.shop.authz.AuthzApplication;
import com.shop.authz.api.Dtos.*;
import com.shop.authz.config.SecurityConfig;
import com.shop.authz.service.AuthorizationService;
import com.shop.authz.service.ManagementService;
import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {AccessController.class, AdminController.class})
@Import({SecurityConfig.class, AuthzApplication.class})
class AuthzControllersTest {
    private static final String SECRET = "authz-test-secret-0123456789abcdef-xyz", KEY = "authz-internal-key-1234567";
    @Autowired MockMvc mvc;
    @MockitoBean AuthorizationService authz;
    @MockitoBean ManagementService mgmt;
    final JwtService jwt = new JwtService(SECRET, 900);
    final UUID me = UUID.randomUUID();
    private String token(String type, String... roles) { return "Bearer " + jwt.issue(me, type, List.of(roles)); }
    private String superAdmin() { return token("SUPER_ADMIN", "SUPER_ADMIN"); }

    // ---------- authn / authz ----------
    @Test void superAdminApiRejectsAnonymousAdminCustomerAndExpiredTokens() throws Exception {
        mvc.perform(get("/api/super-admin/roles")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/super-admin/roles").header("Authorization", token("ADMIN", "ADMIN"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(get("/api/super-admin/roles").header("Authorization", token("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/super-admin/roles").header("Authorization", "Bearer " + new JwtService(SECRET, -5).issue(me, "SUPER_ADMIN", List.of("SUPER_ADMIN")))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/super-admin/roles").header("Authorization", "Bearer x.y.z")).andExpect(status().isUnauthorized());
        verifyNoInteractions(mgmt);
    }
    @Test void everyAdminMutationIsClosedToNonSuperAdmins() throws Exception {
        String admin = token("ADMIN", "ADMIN"); UUID id = UUID.randomUUID();
        mvc.perform(post("/api/super-admin/roles").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"OPS_ROLE\",\"name\":\"Ops\"}")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/super-admin/roles/{id}", id).header("Authorization", admin)).andExpect(status().isForbidden());
        mvc.perform(post("/api/super-admin/role-assignments").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + id + "\",\"roleId\":\"" + id + "\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/super-admin/permission-audit").header("Authorization", admin)).andExpect(status().isForbidden());
        verifyNoInteractions(mgmt);
    }
    @Test void internalEndpointsNeedTheSharedKeyAndRejectJwt() throws Exception {
        String body = "{\"userId\":\"" + me + "\",\"permission\":\"X_PERM\"}";
        mvc.perform(post("/api/internal/authz/check").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/internal/authz/check").header("X-Internal-Key", "wrong-wrong-wrong-wrong").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/internal/authz/check").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        verifyNoInteractions(authz);
    }

    // ---------- /me + check ----------
    @Test void meReturnsCallersRolesAndPermissions() throws Exception {
        when(authz.myAccess(me, "CUSTOMER")).thenReturn(new MyAccess(me, List.of("CUSTOMER"), List.of("PLACE_ORDER")));
        mvc.perform(get("/api/authz/me").header("Authorization", token("CUSTOMER", "CUSTOMER"))).andExpect(status().isOk()).andExpect(jsonPath("$.permissions[0]").value("PLACE_ORDER"));
        mvc.perform(get("/api/authz/me")).andExpect(status().isUnauthorized());
    }
    @Test void checkReturnsDecision() throws Exception {
        when(authz.check(any())).thenReturn(new CheckResponse(false, "NOT_GRANTED", null));
        mvc.perform(post("/api/internal/authz/check").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + me + "\",\"userType\":\"ADMIN\",\"permission\":\"VIEW_ORDERS\",\"context\":{\"request.method\":\"GET\"}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(false)).andExpect(jsonPath("$.reason").value("NOT_GRANTED"));
    }
    @Test void checkValidatesMandatoryFields() throws Exception {
        mvc.perform(post("/api/internal/authz/check").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.userId").exists()).andExpect(jsonPath("$.fieldErrors.permission").exists());
        mvc.perform(post("/api/internal/authz/check").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"bad\",\"permission\":\"X\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(authz);
    }
    @Test void internalAssignRequiresAllThreeFields() throws Exception {
        mvc.perform(post("/api/internal/authz/assign").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + me + "\"}")).andExpect(status().isBadRequest());
        when(mgmt.assignByCode(any(), any(), eq("ADMIN"))).thenThrow(ApiException.forbidden("SUPER_ADMIN_NOT_ASSIGNABLE", "no"));
        mvc.perform(post("/api/internal/authz/assign").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + me + "\",\"roleCode\":\"ADMIN\",\"assignedBy\":\"" + UUID.randomUUID() + "\"}")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SUPER_ADMIN_NOT_ASSIGNABLE"));
    }

    // ---------- roles ----------
    @Test void createRoleValidatesCodeFormat() throws Exception {
        for (String code : List.of("lower", "AB", "1ABC", "HAS SPACE", "A".repeat(41), ""))
            mvc.perform(post("/api/super-admin/roles").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\",\"name\":\"n\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(mgmt);
    }
    @Test void createRoleReturns201AndPassesTheActorFromTheToken() throws Exception {
        when(mgmt.createRole(eq(me), any())).thenReturn(new RoleView(UUID.randomUUID(), "OPS_ROLE", "Ops", false, "ACTIVE", List.of(), null, null, null, 0));
        mvc.perform(post("/api/super-admin/roles").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"OPS_ROLE\",\"name\":\"Ops\"}")).andExpect(status().isCreated()).andExpect(jsonPath("$.code").value("OPS_ROLE"));
        verify(mgmt).createRole(eq(me), argThat(r -> r.code().equals("OPS_ROLE")));
    }
    @Test void duplicateRoleIs409() throws Exception {
        when(mgmt.createRole(any(), any())).thenThrow(ApiException.conflict("ROLE_EXISTS", "Role code already exists"));
        mvc.perform(post("/api/super-admin/roles").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"OPS_ROLE\",\"name\":\"Ops\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROLE_EXISTS"));
    }
    @Test void updateRoleRejectsUnknownStatusAndInvalidUuid() throws Exception {
        mvc.perform(put("/api/super-admin/roles/{id}", UUID.randomUUID()).header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"n\",\"status\":\"DELETED\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/super-admin/roles/{id}", "not-a-uuid").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"n\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }
    @Test void deleteRoleReturns204AndNotFoundIs404() throws Exception {
        UUID ok = UUID.randomUUID(), missing = UUID.randomUUID();
        doThrow(ApiException.notFound("ROLE_NOT_FOUND", "Role not found")).when(mgmt).deactivateRole(me, missing);
        mvc.perform(delete("/api/super-admin/roles/{id}", ok).header("Authorization", superAdmin())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/super-admin/roles/{id}", missing).header("Authorization", superAdmin())).andExpect(status().isNotFound());
    }
    @Test void setPermissionsRequiresListWithNonBlankEntries() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(put("/api/super-admin/roles/{id}/permissions", id).header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/super-admin/roles/{id}/permissions", id).header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"permissionCodes\":[\"\"]}")).andExpect(status().isBadRequest());
        when(mgmt.setRolePermissions(eq(me), eq(id), any())).thenReturn(new RoleView(id, "OPS_ROLE", "Ops", false, "ACTIVE", List.of("A_PERM"), null, null, null, 1));
        mvc.perform(put("/api/super-admin/roles/{id}/permissions", id).header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"permissionCodes\":[\"A_PERM\"]}")).andExpect(status().isOk()).andExpect(jsonPath("$.permissions[0]").value("A_PERM"));
    }

    // ---------- assignments: paging boundaries ----------
    @Test void assignmentPagingIsClampedBeforeReachingTheService() throws Exception {
        when(mgmt.assignments(any(), anyBoolean(), anyInt(), anyInt())).thenReturn(new PageView<>(List.of(), 0, 20, 0));
        mvc.perform(get("/api/super-admin/role-assignments?page=-4&size=100000").header("Authorization", superAdmin())).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        verify(mgmt).assignments(isNull(), eq(true), eq(0), eq(100));
        mvc.perform(get("/api/super-admin/role-assignments?size=0&activeOnly=false").header("Authorization", superAdmin())).andExpect(status().isOk());
        verify(mgmt).assignments(isNull(), eq(false), eq(0), eq(1));
    }
    @Test void auditPagingIsClamped() throws Exception {
        when(mgmt.auditLog(anyInt(), anyInt())).thenReturn(new PageView<>(List.of(), 0, 20, 0));
        mvc.perform(get("/api/super-admin/permission-audit?page=-1&size=999").header("Authorization", superAdmin())).andExpect(status().isOk());
        verify(mgmt).auditLog(0, 100);
    }
    @Test void assignRoleValidatesBodyAndSelfAssignmentIsForbidden() throws Exception {
        mvc.perform(post("/api/super-admin/role-assignments").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        when(mgmt.assign(eq(me), any())).thenThrow(ApiException.forbidden("SELF_ASSIGNMENT", "no"));
        mvc.perform(post("/api/super-admin/role-assignments").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + me + "\",\"roleId\":\"" + UUID.randomUUID() + "\"}")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SELF_ASSIGNMENT"));
    }

    // ---------- permissions & policies validation ----------
    @Test void permissionCodeFormatAndDescriptionLengthAreValidated() throws Exception {
        mvc.perform(post("/api/super-admin/permissions").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"bad code\",\"description\":\"d\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/super-admin/permissions").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"GOOD_CODE\",\"description\":\"" + "d".repeat(201) + "\"}")).andExpect(status().isBadRequest());
        when(mgmt.createPermission(eq(me), any())).thenReturn(new PermissionView(UUID.randomUUID(), "GOOD_CODE", "d", false, "Good Code", "CODE", "GOOD", "ACTIVE", false, null));
        mvc.perform(post("/api/super-admin/permissions").header("Authorization", superAdmin()).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"GOOD_CODE\",\"description\":\"d\"}")).andExpect(status().isCreated());
    }
    @Test void policyValidationCoversEffectConditionAndPriorityBoundaries() throws Exception {
        String t = superAdmin();
        String base = "\"code\":\"POL_ONE\",\"permissionCode\":\"X_PERM\"";
        mvc.perform(post("/api/super-admin/policies").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{" + base + ",\"effect\":\"MAYBE\",\"condition\":{\"a\":1},\"priority\":1}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/super-admin/policies").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{" + base + ",\"effect\":\"ALLOW\",\"condition\":{},\"priority\":1}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/super-admin/policies").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{" + base + ",\"effect\":\"ALLOW\",\"condition\":{\"a\":1},\"priority\":-1}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/super-admin/policies").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{" + base + ",\"effect\":\"ALLOW\",\"condition\":{\"a\":1},\"priority\":10001}")).andExpect(status().isBadRequest());
        when(mgmt.createPolicy(eq(me), any())).thenReturn(new PolicyView(UUID.randomUUID(), "POL_ONE", "X_PERM", "ALLOW", Map.of("a", 1), 10000, "ACTIVE", 1, null));
        mvc.perform(post("/api/super-admin/policies").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{" + base + ",\"effect\":\"ALLOW\",\"condition\":{\"a\":1},\"priority\":10000}")).andExpect(status().isCreated());
        mvc.perform(post("/api/super-admin/policies").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{" + base + ",\"effect\":\"DENY\",\"condition\":{\"a\":1},\"priority\":0}")).andExpect(status().isCreated());
    }
    @Test void unexpectedErrorsDoNotLeakInternals() throws Exception {
        when(mgmt.listRoles(any(), any())).thenThrow(new IllegalStateException("jdbc:postgresql://secret-host"));
        mvc.perform(get("/api/super-admin/roles").header("Authorization", superAdmin())).andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret-host"))));
    }
}
