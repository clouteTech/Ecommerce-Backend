package com.shop.settlement.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.settlement.config.Config;
import com.shop.settlement.domain.Entities.Rule;
import com.shop.settlement.service.SettlementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Finance routes: admins run the money workflow, sellers read only their own figures, nobody else gets in. */
@WebMvcTest(SettlementController.class)
@Import(Config.class)
@TestPropertySource(properties = {"app.jwt-secret=" + SettlementApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=internal-key-0123456789", "app.authz-url=http://127.0.0.1:1",
        "app.order-url=http://127.0.0.1:1", "app.returns-url=http://127.0.0.1:1", "app.seller-url=http://127.0.0.1:1", "app.default-commission-percent=10.00", "app.seed-enabled=false"})
class SettlementApiSecurityTest {
    static final String SECRET = "settlement-web-secret-settlement-web-1234";
    static final String JSON = MediaType.APPLICATION_JSON_VALUE;

    @Autowired MockMvc mvc;
    @MockitoBean SettlementService svc;

    private static String bearer(String type, String... roles) { return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles)); }
    private static final UUID ID = UUID.randomUUID();

    private static final List<String[]> ADMIN_ROUTES = List.of(
            new String[]{"GET", "/api/admin/finance/rules"}, new String[]{"POST", "/api/admin/finance/rules"}, new String[]{"PUT", "/api/admin/finance/rules/" + ID + "/status"},
            new String[]{"GET", "/api/admin/finance/settlements/hold"}, new String[]{"POST", "/api/admin/finance/settlements/run"}, new String[]{"GET", "/api/admin/finance/settlements"},
            new String[]{"GET", "/api/admin/finance/settlements/" + ID}, new String[]{"POST", "/api/admin/finance/settlements/" + ID + "/approve"}, new String[]{"POST", "/api/admin/finance/settlements/" + ID + "/pay"},
            new String[]{"POST", "/api/admin/finance/settlements/" + ID + "/void"}, new String[]{"GET", "/api/admin/finance/commissions"}, new String[]{"GET", "/api/admin/finance/payouts"}, new String[]{"GET", "/api/admin/finance/report"});
    private static final List<String[]> SELLER_ROUTES = List.of(
            new String[]{"GET", "/api/seller/finance/summary"}, new String[]{"GET", "/api/seller/finance/commissions"}, new String[]{"GET", "/api/seller/finance/settlements"},
            new String[]{"GET", "/api/seller/finance/settlements/" + ID}, new String[]{"GET", "/api/seller/finance/payouts"});

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req(String method, String path, String token) {
        var b = switch (method) { case "POST" -> post(path); case "PUT" -> put(path); default -> get(path); };
        b.contentType(JSON).content("{}");
        return token == null ? b : b.header("Authorization", token);
    }

    @Test
    void everyFinanceRouteRejectsAnonymousAndBadTokens() throws Exception {
        String expired = "Bearer " + new JwtService(SECRET, -5).issue(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
        String forged = "Bearer " + new JwtService("another-secret-another-secret-another-1", 600).issue(UUID.randomUUID(), "SUPER_ADMIN", List.of("SUPER_ADMIN"));
        for (String[] r : concat(ADMIN_ROUTES, SELLER_ROUTES)) {
            mvc.perform(req(r[0], r[1], null)).andExpect(status().isUnauthorized());
            mvc.perform(req(r[0], r[1], expired)).andExpect(status().isUnauthorized());
            mvc.perform(req(r[0], r[1], forged)).andExpect(status().isUnauthorized());
            mvc.perform(req(r[0], r[1], "Bearer junk")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void customersAndSellersCannotUseAdminFinance() throws Exception {
        for (String[] r : ADMIN_ROUTES) {
            mvc.perform(req(r[0], r[1], bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
            mvc.perform(req(r[0], r[1], bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void adminsAndCustomersCannotUseSellerFinance() throws Exception {
        for (String[] r : SELLER_ROUTES) {
            mvc.perform(req(r[0], r[1], bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden());
            mvc.perform(req(r[0], r[1], bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isForbidden());
            mvc.perform(req(r[0], r[1], bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void theInternalKeyDoesNotOpenFinance() throws Exception {
        mvc.perform(get("/api/admin/finance/report").header("X-Internal-Key", "internal-key-0123456789")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/seller/finance/summary").header("X-Internal-Key", "internal-key-0123456789")).andExpect(status().isUnauthorized());
    }

    // ---- rules ----

    @Test
    void ruleBodiesAreValidatedIncludingTheRateRange() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        for (String bad : List.of("{}", "{\"scopeType\":\"REGION\",\"ratePercent\":5}", "{\"scopeType\":\"GLOBAL\"}", "{\"scopeType\":\"GLOBAL\",\"ratePercent\":-0.01}", "{\"scopeType\":\"GLOBAL\",\"ratePercent\":50.01}",
                "{\"scopeType\":\"GLOBAL\",\"ratePercent\":5.123}", "{\"scopeType\":\"GLOBAL\",\"ratePercent\":100}", "{\"scopeType\":\"SELLER\",\"scopeValue\":\"" + "s".repeat(41) + "\",\"ratePercent\":5}", "{\"scopeType\":\"GLOBAL\",\"ratePercent\":\"abc\"}"))
            mvc.perform(post("/api/admin/finance/rules").header("Authorization", a).contentType(JSON).content(bad)).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
    }

    @Test
    void ruleRateBoundariesAreAccepted() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        when(svc.createRule(any(), any(), any(), any())).thenReturn(new Rule());
        for (String rate : List.of("0", "0.00", "0.01", "12.5", "50", "50.00"))
            mvc.perform(post("/api/admin/finance/rules").header("Authorization", a).contentType(JSON).content("{\"scopeType\":\"GLOBAL\",\"ratePercent\":" + rate + "}")).andExpect(status().isCreated());
        verify(svc, times(6)).createRule(any(), eq("GLOBAL"), isNull(), any());
        verify(svc, times(2)).createRule(any(), eq("GLOBAL"), isNull(), argThatDecimal("50.00"));   // "50" and "50.00"
    }

    private static BigDecimal argThatDecimal(String v) { return org.mockito.ArgumentMatchers.argThat(x -> x != null && x.compareTo(new BigDecimal(v)) == 0); }

    @Test
    void aDuplicateRuleIs409AndStatusChangesAreRestrictedToTwoValues() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        when(svc.createRule(any(), any(), any(), any())).thenThrow(ApiException.conflict("RULE_EXISTS", "There is already an active global rule; deactivate it first"));
        mvc.perform(post("/api/admin/finance/rules").header("Authorization", a).contentType(JSON).content("{\"scopeType\":\"GLOBAL\",\"ratePercent\":5}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RULE_EXISTS"));
        when(svc.setRuleStatus(any(), eq(ID), any())).thenReturn(new Rule());
        for (String s : List.of("ACTIVE", "INACTIVE")) mvc.perform(put("/api/admin/finance/rules/" + ID + "/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"" + s + "\"}")).andExpect(status().isOk());
        for (String s : List.of("DELETED", "active", "")) mvc.perform(put("/api/admin/finance/rules/" + ID + "/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"" + s + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/finance/rules/not-a-uuid/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"ACTIVE\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    // ---- run / pay ----

    @Test
    void aRunNeedsBothDatesInIsoFormat() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        for (String bad : List.of("{}", "{\"periodStart\":\"2026-01-01T00:00:00Z\"}", "{\"periodEnd\":\"2026-01-31T00:00:00Z\"}", "{\"periodStart\":\"yesterday\",\"periodEnd\":\"2026-01-31T00:00:00Z\"}", "{\"periodStart\":\"2026-01-01\",\"periodEnd\":\"2026-01-31\"}"))
            mvc.perform(post("/api/admin/finance/settlements/run").header("Authorization", a).contentType(JSON).content(bad)).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
        when(svc.run(any(), eq(Instant.parse("2026-01-01T00:00:00Z")), eq(Instant.parse("2026-01-31T00:00:00Z")))).thenReturn(new SettlementService.RunResult(2, 1, List.of()));
        mvc.perform(post("/api/admin/finance/settlements/run").header("Authorization", a).contentType(JSON).content("{\"periodStart\":\"2026-01-01T00:00:00Z\",\"periodEnd\":\"2026-01-31T00:00:00Z\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.newCommissions").value(2)).andExpect(jsonPath("$.refundsApplied").value(1)).andExpect(jsonPath("$.settlements").isEmpty());
    }

    @Test
    void invalidPeriodsFromTheServiceAre400() throws Exception {
        when(svc.run(any(), any(), any())).thenThrow(ApiException.badRequest("INVALID_PERIOD", "The period end must be after its start"));
        mvc.perform(post("/api/admin/finance/settlements/run").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"periodStart\":\"2026-02-01T00:00:00Z\",\"periodEnd\":\"2026-01-01T00:00:00Z\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PERIOD"));
    }

    @Test
    void thePaymentReferenceHasALengthRange() throws Exception {
        String a = bearer("SUPER_ADMIN", "SUPER_ADMIN");
        for (String bad : List.of("{}", "{\"bankRef\":\"abc\"}", "{\"bankRef\":\"   \"}", "{\"bankRef\":\"" + "x".repeat(61) + "\"}"))
            mvc.perform(post("/api/admin/finance/settlements/" + ID + "/pay").header("Authorization", a).contentType(JSON).content(bad)).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
        when(svc.markPaid(any(), eq(ID), any())).thenReturn(null);
        for (String ok : List.of("abcd", "x".repeat(60))) mvc.perform(post("/api/admin/finance/settlements/" + ID + "/pay").header("Authorization", a).contentType(JSON).content("{\"bankRef\":\"" + ok + "\"}")).andExpect(status().isOk());
    }

    @Test
    void workflowConflictsAreReportedAs409() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        when(svc.approve(any(), eq(ID))).thenThrow(ApiException.conflict("NOT_DRAFT", "Only draft settlements can be approved"));
        when(svc.markPaid(any(), eq(ID), any())).thenThrow(ApiException.conflict("NOT_APPROVED", "Only approved settlements can be paid"));
        when(svc.voidDraft(any(), eq(ID))).thenThrow(ApiException.conflict("NOT_DRAFT", "Only draft settlements can be voided"));
        mvc.perform(post("/api/admin/finance/settlements/" + ID + "/approve").header("Authorization", a)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_DRAFT"));
        mvc.perform(post("/api/admin/finance/settlements/" + ID + "/pay").header("Authorization", a).contentType(JSON).content("{\"bankRef\":\"UTR-12345\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_APPROVED"));
        mvc.perform(post("/api/admin/finance/settlements/" + ID + "/void").header("Authorization", a)).andExpect(status().isConflict());
    }

    @Test
    void unknownSettlementsAre404AndMalformedIdsAre400() throws Exception {
        when(svc.adminOne(any(), eq(ID))).thenThrow(ApiException.notFound("SETTLEMENT_NOT_FOUND", "Settlement not found"));
        mvc.perform(get("/api/admin/finance/settlements/" + ID).header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SETTLEMENT_NOT_FOUND"));
        mvc.perform(get("/api/admin/finance/settlements/12345").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isBadRequest());
    }

    @Test
    void adminAndSellerListsUseTheirPagingDefaults() throws Exception {
        when(svc.adminSettlements(any(), any(), any(), anyInt(), anyInt())).thenReturn(new SettlementService.PageResult<>(List.of(), 0, 15, 0, 0));
        when(svc.sellerSettlements(any(), anyInt(), anyInt())).thenReturn(new SettlementService.PageResult<>(List.of(), 0, 10, 0, 0));
        mvc.perform(get("/api/admin/finance/settlements").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.totalPages").value(0));
        verify(svc).adminSettlements(any(), isNull(), isNull(), eq(0), eq(15));
        mvc.perform(get("/api/seller/finance/settlements").header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isOk());
        verify(svc).sellerSettlements(any(), eq(0), eq(10));
        mvc.perform(get("/api/admin/finance/settlements").param("sellerId", "s1").param("status", "PAID").param("page", "3").param("size", "5").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk());
        verify(svc).adminSettlements(any(), eq("s1"), eq("PAID"), eq(3), eq(5));
        mvc.perform(get("/api/admin/finance/settlements").param("page", "x").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isBadRequest());
    }

    @Test
    void theSellerIdentityComesFromTheTokenNeverFromTheRequest() throws Exception {
        UUID me = UUID.randomUUID();
        when(svc.sellerSummary(any())).thenReturn(Map.of("rate", 10));
        mvc.perform(get("/api/seller/finance/summary").param("sellerId", "someone-else").header("Authorization", "Bearer " + new JwtService(SECRET, 600).issue(me, "SELLER", List.of("SELLER"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rate").value(10));
        verify(svc).sellerSummary(org.mockito.ArgumentMatchers.argThat(u -> u.userId().equals(me)));
    }

    @Test
    void anotherSellersSettlementIs404ForTheSeller() throws Exception {
        when(svc.sellerOne(any(), eq(ID))).thenThrow(ApiException.notFound("SETTLEMENT_NOT_FOUND", "Settlement not found"));
        mvc.perform(get("/api/seller/finance/settlements/" + ID).header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isNotFound());
    }

    @Test
    void permissionDeniedFromTheServiceIs403() throws Exception {
        when(svc.platformReport(any())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the VIEW_REPORTS permission"));
        mvc.perform(get("/api/admin/finance/report").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
    }

    @SafeVarargs
    private static <T> List<T> concat(List<T>... lists) { List<T> out = new java.util.ArrayList<>(); for (List<T> l : lists) out.addAll(l); return out; }
}
