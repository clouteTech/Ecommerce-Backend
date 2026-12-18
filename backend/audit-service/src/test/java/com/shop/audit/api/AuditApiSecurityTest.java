package com.shop.audit.api;

import com.shop.audit.config.Config;
import com.shop.audit.service.AuditService;
import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** The audit trail is read-only and admin-only: verify the filter chain, parameter binding and error mapping with a mocked service. */
@WebMvcTest(AuditController.class)
@Import(Config.class)
@TestPropertySource(properties = {"app.jwt-secret=" + AuditApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=internal-key-0123456789",
        "app.authz-url=http://127.0.0.1:1", "app.identity-url=http://127.0.0.1:1"})
class AuditApiSecurityTest {
    static final String SECRET = "audit-test-secret-audit-test-secret-12345";
    static final String[] READ_PATHS = {"/api/admin/audit/logs", "/api/admin/audit/admin-activity", "/api/admin/audit/security", "/api/admin/audit/config-changes", "/api/admin/audit/stats"};

    @Autowired MockMvc mvc;
    @MockitoBean AuditService svc;

    private static String bearer(String type, String... roles) {
        return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles));
    }

    @Test
    void everyAuditRouteRejectsAnonymousCallers() throws Exception {
        for (String p : READ_PATHS) mvc.perform(get(p)).andExpect(status().isUnauthorized());
        verifyNoInteractions(svc);
    }

    @Test
    void everyAuditRouteRejectsBadTokens() throws Exception {
        String expired = "Bearer " + new JwtService(SECRET, -5).issue(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
        String forged = "Bearer " + new JwtService("some-other-secret-some-other-secret-1234", 600).issue(UUID.randomUUID(), "SUPER_ADMIN", List.of("SUPER_ADMIN"));
        for (String p : READ_PATHS) {
            mvc.perform(get(p).header("Authorization", expired)).andExpect(status().isUnauthorized());
            mvc.perform(get(p).header("Authorization", forged)).andExpect(status().isUnauthorized());
            mvc.perform(get(p).header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void customersAndSellersCannotReadTheAuditTrail() throws Exception {
        for (String p : READ_PATHS) {
            mvc.perform(get(p).header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
            mvc.perform(get(p).header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void theInternalKeyDoesNotGiveAccessToAdminAuditRoutes() throws Exception {
        mvc.perform(get("/api/admin/audit/logs").header("X-Internal-Key", "internal-key-0123456789")).andExpect(status().isUnauthorized());
    }

    @Test
    void adminsGetPagedLogsAndFiltersAreBoundByName() throws Exception {
        when(svc.logs(any(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new AuditService.PageResult(List.of(Map.of("event_type", "OrderCreated")), 2, 50, 101, 3));
        mvc.perform(get("/api/admin/audit/logs").param("source", "order-service").param("type", "OrderCreated").param("q", "ORD-1")
                        .param("from", "2026-01-01T00:00:00Z").param("to", "2026-02-01T00:00:00Z").param("page", "2").param("size", "50")
                        .header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].event_type").value("OrderCreated"))
                .andExpect(jsonPath("$.page").value(2)).andExpect(jsonPath("$.size").value(50)).andExpect(jsonPath("$.total").value(101)).andExpect(jsonPath("$.totalPages").value(3));
        verify(svc).logs(any(), eq("order-service"), eq("OrderCreated"), eq("ORD-1"), eq("2026-01-01T00:00:00Z"), eq("2026-02-01T00:00:00Z"), eq(2), eq(50));
    }

    @Test
    void pagingDefaultsToFirstPageOfTwenty() throws Exception {
        when(svc.configChanges(any(), anyInt(), anyInt())).thenReturn(new AuditService.PageResult(List.of(), 0, 20, 0, 0));
        mvc.perform(get("/api/admin/audit/config-changes").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        verify(svc).configChanges(any(), eq(0), eq(20));
    }

    @Test
    void nonNumericPagingIsA400NotA500() throws Exception {
        mvc.perform(get("/api/admin/audit/logs").param("page", "abc").header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        verifyNoInteractions(svc);
    }

    @Test
    void permissionDeniedByTheServiceIs403() throws Exception {
        when(svc.stats(any())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the VIEW_AUDIT_LOGS permission"));
        mvc.perform(get("/api/admin/audit/stats").header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
    }

    @Test
    void auditRecordsCannotBeWrittenChangedOrDeletedOverHttp() throws Exception {
        String admin = bearer("SUPER_ADMIN", "SUPER_ADMIN");
        for (String p : READ_PATHS) {
            mvc.perform(post(p).header("Authorization", admin)).andExpect(status().isMethodNotAllowed());
            mvc.perform(put(p).header("Authorization", admin)).andExpect(status().isMethodNotAllowed());
            mvc.perform(delete(p).header("Authorization", admin)).andExpect(status().isMethodNotAllowed());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void statsReturnTheServiceMapUnchanged() throws Exception {
        when(svc.stats(any())).thenReturn(Map.of("total", 7, "last24h", 2, "securityWarnings", 0));
        mvc.perform(get("/api/admin/audit/stats").header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(7)).andExpect(jsonPath("$.last24h").value(2));
    }

    @Test
    void adminActivityAndSecurityFiltersArePassedThrough() throws Exception {
        when(svc.adminActivity(any(), any(), anyInt(), anyInt())).thenReturn(new AuditService.PageResult(List.of(), 0, 20, 0, 0));
        when(svc.security(any(), any(), anyInt(), anyInt())).thenReturn(new AuditService.PageResult(List.of(), 0, 20, 0, 0));
        mvc.perform(get("/api/admin/audit/admin-activity").param("admin", "admin-9").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk());
        mvc.perform(get("/api/admin/audit/security").param("severity", "WARN").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk());
        verify(svc).adminActivity(any(), eq("admin-9"), eq(0), eq(20));
        verify(svc).security(any(), eq("WARN"), eq(0), eq(20));
    }
}
