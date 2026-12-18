package com.shop.config.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.config.config.Config;
import com.shop.config.service.ConfigService;
import com.shop.config.service.HealthService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Public read of storefront settings, admin-only management, and internal-only live reads for other services. */
@WebMvcTest(ConfigController.class)
@Import(Config.class)
@TestPropertySource(properties = {"app.jwt-secret=" + ConfigApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=" + ConfigApiSecurityTest.KEY, "app.authz-url=http://127.0.0.1:1"})
class ConfigApiSecurityTest {
    static final String SECRET = "config-test-secret-config-test-secret-1234";
    static final String KEY = "internal-key-0123456789";

    @Autowired MockMvc mvc;
    @MockitoBean ConfigService svc;
    @MockitoBean HealthService health;

    private static String bearer(String type, String... roles) {
        return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles));
    }
    private static final String JSON = MediaType.APPLICATION_JSON_VALUE;

    // ---- public ----

    @Test
    void storefrontSettingsAreReadableWithoutSigningIn() throws Exception {
        when(svc.publicView("u1")).thenReturn(Map.of("settings", Map.of("site.name", "MarketHub"), "flags", Map.of("reviews_enabled", true)));
        mvc.perform(get("/api/config/public").param("subject", "u1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.settings['site.name']").value("MarketHub")).andExpect(jsonPath("$.flags.reviews_enabled").value(true));
    }

    @Test
    void publicConfigCannotBeWrittenOverHttp() throws Exception {
        mvc.perform(post("/api/config/public")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/config/public")).andExpect(status().isUnauthorized());
    }

    // ---- admin gate ----

    private static final String[] ADMIN_GETS = {"/api/admin/config/settings", "/api/admin/config/system", "/api/admin/config/security", "/api/admin/config/flags", "/api/admin/config/requests", "/api/admin/config/health"};

    @Test
    void everyAdminRouteRejectsAnonymousExpiredForgedAndNonAdminCallers() throws Exception {
        String expired = "Bearer " + new JwtService(SECRET, -5).issue(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
        String forged = "Bearer " + new JwtService("another-secret-another-secret-another-1", 600).issue(UUID.randomUUID(), "SUPER_ADMIN", List.of("SUPER_ADMIN"));
        for (String p : ADMIN_GETS) {
            mvc.perform(get(p)).andExpect(status().isUnauthorized());
            mvc.perform(get(p).header("Authorization", expired)).andExpect(status().isUnauthorized());
            mvc.perform(get(p).header("Authorization", forged)).andExpect(status().isUnauthorized());
            mvc.perform(get(p).header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
            mvc.perform(get(p).header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
        }
        mvc.perform(put("/api/admin/config/system/tax.gst_percent").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(JSON).content("{\"value\":\"0\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/config/requests/" + UUID.randomUUID() + "/decision").header("Authorization", bearer("SELLER", "SELLER")).contentType(JSON).content("{\"approve\":true}")).andExpect(status().isForbidden());
        verifyNoInteractions(svc);
        verifyNoInteractions(health);
    }

    @Test
    void adminsReachTheListings() throws Exception {
        when(svc.settings(any())).thenReturn(List.of(Map.of("key", "site.name", "value", "MarketHub")));
        when(health.check(any())).thenReturn(List.of(Map.of("service", "identity", "status", "UP")));
        mvc.perform(get("/api/admin/config/settings").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].key").value("site.name"));
        mvc.perform(get("/api/admin/config/health").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("UP"));
    }

    @Test
    void theRequestsListPassesTheStatusFilter() throws Exception {
        when(svc.requests(any(), any())).thenReturn(List.of());
        mvc.perform(get("/api/admin/config/requests").param("status", "PENDING").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk());
        verify(svc).requests(any(), eq("PENDING"));
    }

    // ---- validation ----

    @Test
    void valueBodiesAreValidated() throws Exception {
        String admin = bearer("ADMIN", "ADMIN");
        for (String body : List.of("{}", "{\"value\":\"\"}", "{\"value\":\"   \"}", "{\"value\":\"" + "v".repeat(501) + "\"}", "{\"value\":\"1\",\"reason\":\"" + "r".repeat(301) + "\"}")) {
            mvc.perform(put("/api/admin/config/settings/site.name").header("Authorization", admin).contentType(JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
            mvc.perform(put("/api/admin/config/system/tax.gst_percent").header("Authorization", admin).contentType(JSON).content(body)).andExpect(status().isBadRequest());
            mvc.perform(put("/api/admin/config/security/security.lockout_minutes").header("Authorization", admin).contentType(JSON).content(body)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void aValidValueBodyIsPassedWithTheKeyAndReason() throws Exception {
        when(svc.changeSystem(any(), eq("tax.gst_percent"), eq("12"), eq("festival"))).thenReturn(Map.of("applied", false, "requestId", "r-1"));
        mvc.perform(put("/api/admin/config/system/tax.gst_percent").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"value\":\"12\",\"reason\":\"festival\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(false));
        when(svc.setSetting(any(), eq("site.name"), eq("Shop"))).thenReturn(Map.of("applied", true));
        mvc.perform(put("/api/admin/config/settings/site.name").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"value\":\"Shop\"}")).andExpect(status().isOk());
        when(svc.changeSecurity(any(), eq("security.lockout_minutes"), eq("20"), any())).thenReturn(Map.of("applied", false));
        mvc.perform(put("/api/admin/config/security/security.lockout_minutes").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"value\":\"20\"}")).andExpect(status().isOk());
    }

    @Test
    void newFlagKeysFollowTheNamingRule() throws Exception {
        String admin = bearer("ADMIN", "ADMIN");
        for (String key : List.of("Upper", "1starts_digit", "ab", "has-dash", "has space", "x".repeat(61), ""))
            mvc.perform(post("/api/admin/config/flags").header("Authorization", admin).contentType(JSON).content("{\"key\":\"" + key + "\",\"description\":\"A flag\",\"enabled\":true}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.key").exists());
        mvc.perform(post("/api/admin/config/flags").header("Authorization", admin).contentType(JSON).content("{\"key\":\"good_key\",\"description\":\"ab\",\"enabled\":true}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.description").exists());
        verifyNoInteractions(svc);
    }

    @Test
    void aValidNewFlagIsCreatedWith201() throws Exception {
        when(svc.createFlag(any(), eq("new_checkout"), eq("New checkout flow"), eq(true))).thenReturn(Map.of("key", "new_checkout", "enabled", true));
        mvc.perform(post("/api/admin/config/flags").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"key\":\"new_checkout\",\"description\":\"New checkout flow\",\"enabled\":true}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.key").value("new_checkout"));
        String sixty = "a" + "b".repeat(59);
        mvc.perform(post("/api/admin/config/flags").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"key\":\"" + sixty + "\",\"description\":\"boundary\",\"enabled\":false}")).andExpect(status().isCreated());
    }

    @Test
    void duplicateFlagsAreA409FromTheService() throws Exception {
        when(svc.createFlag(any(), any(), any(), anyBoolean())).thenThrow(ApiException.conflict("FLAG_EXISTS", "A flag with this key already exists"));
        mvc.perform(post("/api/admin/config/flags").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"key\":\"dup_flag\",\"description\":\"dup flag\",\"enabled\":true}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FLAG_EXISTS"));
    }

    @Test
    void rolloutBoundariesAre0To100() throws Exception {
        String admin = bearer("ADMIN", "ADMIN");
        when(svc.setFlag(any(), eq("reviews_enabled"), anyBoolean(), anyInt())).thenReturn(Map.of("ok", true));
        for (int pct : new int[]{-1, 101, 1000}) mvc.perform(put("/api/admin/config/flags/reviews_enabled").header("Authorization", admin).contentType(JSON).content("{\"enabled\":true,\"rolloutPercent\":" + pct + "}")).andExpect(status().isBadRequest());
        for (int pct : new int[]{0, 50, 100}) mvc.perform(put("/api/admin/config/flags/reviews_enabled").header("Authorization", admin).contentType(JSON).content("{\"enabled\":true,\"rolloutPercent\":" + pct + "}")).andExpect(status().isOk());
        mvc.perform(put("/api/admin/config/flags/reviews_enabled").header("Authorization", admin).contentType(JSON).content("{\"enabled\":\"maybe\",\"rolloutPercent\":10}")).andExpect(status().isBadRequest());
    }

    @Test
    void decisionsNeedAWellFormedIdAndAnAcceptableNote() throws Exception {
        String admin = bearer("SUPER_ADMIN", "SUPER_ADMIN");
        mvc.perform(post("/api/admin/config/requests/not-a-uuid/decision").header("Authorization", admin).contentType(JSON).content("{\"approve\":true}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(post("/api/admin/config/requests/" + UUID.randomUUID() + "/decision").header("Authorization", admin).contentType(JSON).content("{\"approve\":true,\"note\":\"" + "n".repeat(301) + "\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
        UUID id = UUID.randomUUID();
        when(svc.decide(any(), eq(id), eq(false), eq("too low"))).thenReturn(Map.of("id", id, "status", "REJECTED"));
        mvc.perform(post("/api/admin/config/requests/" + id + "/decision").header("Authorization", admin).contentType(JSON).content("{\"approve\":false,\"note\":\"too low\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
    }

    @Test
    void selfApprovalFromTheServiceIs403WithItsCode() throws Exception {
        when(svc.decide(any(), any(), anyBoolean(), any())).thenThrow(ApiException.forbidden("SELF_APPROVAL", "You cannot approve your own change; another administrator must"));
        mvc.perform(post("/api/admin/config/requests/" + UUID.randomUUID() + "/decision").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"approve\":true}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SELF_APPROVAL"));
    }

    @Test
    void unknownKeysFromTheServiceAre404() throws Exception {
        when(svc.setSetting(any(), eq("nope"), any())).thenThrow(ApiException.notFound("SETTING_NOT_FOUND", "Not found"));
        mvc.perform(put("/api/admin/config/settings/nope").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"value\":\"x\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SETTING_NOT_FOUND"));
    }

    // ---- internal ----

    @Test
    void internalReadsRequireTheInternalKeyNotAUserToken() throws Exception {
        mvc.perform(get("/api/internal/config/tax.gst_percent")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/internal/config/tax.gst_percent").header("X-Internal-Key", "wrong-key-wrong-key-wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/internal/config/tax.gst_percent").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/internal/config/flags/cod_enabled")).andExpect(status().isUnauthorized());
        verifyNoInteractions(svc);
    }

    @Test
    void internalValueLookupReturnsTheValueOrJustTheKey() throws Exception {
        when(svc.value("tax.gst_percent")).thenReturn(Optional.of("18"));
        when(svc.value("unknown.key")).thenReturn(Optional.empty());
        mvc.perform(get("/api/internal/config/tax.gst_percent").header("X-Internal-Key", KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("tax.gst_percent")).andExpect(jsonPath("$.value").value("18"));
        mvc.perform(get("/api/internal/config/unknown.key").header("X-Internal-Key", KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("unknown.key")).andExpect(jsonPath("$.value").doesNotExist());
    }

    @Test
    void internalFlagLookupDistinguishesUnknownFromOff() throws Exception {
        when(svc.flag("cod_enabled", "u9")).thenReturn(Optional.of(true));
        when(svc.flag("old_flag", null)).thenReturn(Optional.empty());
        mvc.perform(get("/api/internal/config/flags/cod_enabled").param("subject", "u9").header("X-Internal-Key", KEY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.known").value(true));
        mvc.perform(get("/api/internal/config/flags/old_flag").header("X-Internal-Key", KEY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.known").value(false));
    }
}
