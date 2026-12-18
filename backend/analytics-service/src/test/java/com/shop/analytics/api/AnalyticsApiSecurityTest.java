package com.shop.analytics.api;

import com.shop.analytics.config.Config;
import com.shop.analytics.service.AnalyticsService;
import com.shop.common.security.AuthUser;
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
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real Spring Security filter chain with a mocked service: who may call which analytics route, and what the responses look like. */
@WebMvcTest(AnalyticsController.class)
@Import(Config.class)
@TestPropertySource(properties = {
        "app.jwt-secret=" + AnalyticsApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=internal-key-0123456789",
        "app.authz-url=http://127.0.0.1:1", "app.order-url=http://127.0.0.1:1", "app.pricing-url=http://127.0.0.1:1",
        "app.customer-url=http://127.0.0.1:1", "app.seller-url=http://127.0.0.1:1"})
class AnalyticsApiSecurityTest {
    static final String SECRET = "analytics-test-secret-analytics-test-1234";

    @Autowired MockMvc mvc;
    @MockitoBean AnalyticsService svc;

    private static String bearer(String type, String... roles) {
        return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles));
    }

    @Test
    void adminRoutesRejectRequestsWithoutAToken() throws Exception {
        mvc.perform(get("/api/admin/analytics/overview")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/analytics/daily")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/analytics/refresh")).andExpect(status().isUnauthorized());
        verifyNoInteractions(svc);
    }

    @Test
    void expiredWrongSecretAndGarbageTokensAreUnauthorized() throws Exception {
        String expired = "Bearer " + new JwtService(SECRET, -60).issue(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
        String forged = "Bearer " + new JwtService("another-secret-another-secret-another-1", 600).issue(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", expired)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", forged)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", "Bearer abc.def.ghi")).andExpect(status().isUnauthorized());
        verifyNoInteractions(svc);
    }

    @Test
    void customersAndSellersAreForbiddenFromAdminReports() throws Exception {
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/analytics/sellers").header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/analytics/refresh").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
        verifyNoInteractions(svc);
    }

    @Test
    void adminAndSuperAdminCanReadTheOverviewAndTheServiceReceivesTheCaller() throws Exception {
        UUID id = UUID.randomUUID();
        when(svc.overview(any(), eq("2026-01-01"), eq("2026-01-31"))).thenReturn(Map.of("paid", 3, "revenue", "1200.50"));
        String token = "Bearer " + new JwtService(SECRET, 600).issue(id, "ADMIN", List.of("ADMIN"));
        mvc.perform(get("/api/admin/analytics/overview").param("from", "2026-01-01").param("to", "2026-01-31").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paid").value(3)).andExpect(jsonPath("$.revenue").value("1200.50"));
        verify(svc).overview(argThat((AuthUser u) -> u.userId().equals(id) && u.userType().equals("ADMIN")), eq("2026-01-01"), eq("2026-01-31"));

        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isOk());
    }

    @Test
    void businessRuleFailuresFromTheServiceBecomeStructuredClientErrors() throws Exception {
        when(svc.daily(any(), any(), any())).thenThrow(ApiException.badRequest("RANGE_INVALID", "The start date must not be after the end date"));
        mvc.perform(get("/api/admin/analytics/daily").param("from", "2026-02-01").param("to", "2026-01-01").header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RANGE_INVALID")).andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void permissionDeniedFromTheServiceIs403WithItsCode() throws Exception {
        when(svc.sellers(any(), any(), any())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the VIEW_REPORTS permission"));
        mvc.perform(get("/api/admin/analytics/sellers").header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
    }

    @Test
    void emptyResultsAreAnEmptyJsonArrayNotAnError() throws Exception {
        when(svc.products(any(), any(), any(), anyInt())).thenReturn(List.of());
        mvc.perform(get("/api/admin/analytics/products").header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test
    void csvExportIsADownloadWithNosniff() throws Exception {
        when(svc.dailyCsv(any(), any(), any())).thenReturn("date,orders_placed\n2026-01-01,2\n");
        mvc.perform(get("/api/admin/analytics/daily.csv").header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("daily-metrics.csv")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().string("date,orders_placed\n2026-01-01,2\n"));
    }

    @Test
    void refreshChecksThePermissionThenPullsFacts() throws Exception {
        mvc.perform(post("/api/admin/analytics/refresh").header("Authorization", bearer("ADMIN", "ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("refreshed"));
        var order = inOrder(svc);
        order.verify(svc).requireReports(any());
        order.verify(svc).pullFacts();
    }

    @Test
    void refreshDoesNotPullWhenThePermissionCheckFails() throws Exception {
        doThrow(ApiException.forbidden("PERMISSION_DENIED", "no")).when(svc).requireReports(any());
        mvc.perform(post("/api/admin/analytics/refresh").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden());
        verify(svc, never()).pullFacts();
    }

    @Test
    void wrongHttpMethodIs405() throws Exception {
        mvc.perform(get("/api/admin/analytics/refresh").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void sellerDashboardIsOnlyForSellers() throws Exception {
        when(svc.sellerDashboard(any(), any(), any())).thenReturn(Map.of("revenue", 10));
        mvc.perform(get("/api/seller/analytics/dashboard").header("Authorization", bearer("SELLER", "SELLER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revenue").value(10));
        mvc.perform(get("/api/seller/analytics/dashboard").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/seller/analytics/dashboard").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/seller/analytics/dashboard")).andExpect(status().isUnauthorized());
    }

    @Test
    void internalKeyDoesNotOpenAdminRoutes() throws Exception {
        mvc.perform(get("/api/admin/analytics/overview").header("X-Internal-Key", "internal-key-0123456789")).andExpect(status().isUnauthorized());
    }

    @Test
    void unknownRoutesRequireAuthenticationFirst() throws Exception {
        mvc.perform(get("/api/anything-else")).andExpect(status().isUnauthorized());
    }
}
