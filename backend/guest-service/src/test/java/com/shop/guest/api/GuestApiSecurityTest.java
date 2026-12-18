package com.shop.guest.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.guest.config.Config;
import com.shop.guest.service.GuestService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Visitors may create sessions and log activity without signing in; converting a session needs a signed-in user; statistics are admin-only. */
@WebMvcTest(GuestController.class)
@Import(Config.class)
@TestPropertySource(properties = {"app.jwt-secret=" + GuestApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=internal-key-0123456789",
        "app.authz-url=http://127.0.0.1:1", "app.session-ttl-days=7", "app.max-activities-per-session=500"})
class GuestApiSecurityTest {
    static final String SECRET = "guest-test-secret-guest-test-secret-123456";

    @Autowired MockMvc mvc;
    @MockitoBean GuestService svc;

    private static String bearer(String type, String... roles) {
        return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles));
    }

    @Test
    void anAnonymousVisitorCanStartASessionAndTheUserAgentIsForwarded() throws Exception {
        when(svc.create("Test-Agent/1")).thenReturn(Map.of("sessionKey", "abc123", "expiresAt", Instant.parse("2027-01-01T00:00:00Z")));
        mvc.perform(post("/api/guest/sessions").header("User-Agent", "Test-Agent/1"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.sessionKey").value("abc123")).andExpect(jsonPath("$.expiresAt").exists());
    }

    @Test
    void anAnonymousVisitorCanLogValidActivity() throws Exception {
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionKey\":\"abc\",\"type\":\"SEARCH\",\"reference\":\"mug\",\"detail\":\"first page\"}"))
                .andExpect(status().isNoContent());
        verify(svc).log("abc", "SEARCH", "mug", "first page");
    }

    @Test
    void everyAllowedActivityTypeIsAccepted() throws Exception {
        for (String t : List.of("PAGE_VIEW", "SEARCH", "PRODUCT_VIEW", "CATEGORY_VIEW", "ADD_TO_CART"))
            mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"k\",\"type\":\"" + t + "\"}")).andExpect(status().isNoContent());
    }

    @Test
    void invalidActivityBodiesAreRejectedWithFieldErrors() throws Exception {
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"\",\"type\":\"HACK\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.sessionKey").exists()).andExpect(jsonPath("$.fieldErrors.type").exists());
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"SEARCH\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.sessionKey").exists());
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"" + "k".repeat(65) + "\",\"type\":\"SEARCH\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"k\",\"type\":\"SEARCH\",\"reference\":\"" + "r".repeat(121) + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"k\",\"type\":\"SEARCH\",\"detail\":\"" + "d".repeat(201) + "\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
    }

    @Test
    void boundaryLengthsAreAccepted() throws Exception {
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON)
                .content("{\"sessionKey\":\"" + "k".repeat(64) + "\",\"type\":\"SEARCH\",\"reference\":\"" + "r".repeat(120) + "\",\"detail\":\"" + "d".repeat(200) + "\"}")).andExpect(status().isNoContent());
    }

    @Test
    void malformedMissingOrWrongTypedBodiesAreClientErrors() throws Exception {
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON).content("{bad")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/guest/activity").contentType(MediaType.TEXT_PLAIN).content("x")).andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void anUnknownSessionFromTheServiceIs404() throws Exception {
        doThrow(ApiException.notFound("SESSION_NOT_FOUND", "This guest session is not active")).when(svc).log(any(), any(), any(), any());
        mvc.perform(post("/api/guest/activity").contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"gone\",\"type\":\"PAGE_VIEW\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
    }

    @Test
    void convertingASessionRequiresASignedInUserAndUsesTheTokenIdentity() throws Exception {
        mvc.perform(post("/api/guest/sessions/convert").contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"abc\"}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(svc);
        UUID id = UUID.randomUUID();
        String token = "Bearer " + new JwtService(SECRET, 600).issue(id, "CUSTOMER", List.of("CUSTOMER"));
        mvc.perform(post("/api/guest/sessions/convert").header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"abc\"}")).andExpect(status().isNoContent());
        verify(svc).convert(org.mockito.ArgumentMatchers.argThat(u -> u.userId().equals(id)), eq("abc"));
    }

    @Test
    void convertRejectsExpiredAndForgedTokensAndABlankKey() throws Exception {
        String expired = "Bearer " + new JwtService(SECRET, -5).issue(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
        mvc.perform(post("/api/guest/sessions/convert").header("Authorization", expired).contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"abc\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/guest/sessions/convert").header("Authorization", "Bearer x.y.z").contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"abc\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/guest/sessions/convert").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content("{\"sessionKey\":\"\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
    }

    @Test
    void statsAreOnlyForAdmins() throws Exception {
        when(svc.stats(any())).thenReturn(Map.of("total", 4));
        mvc.perform(get("/api/admin/guest/stats")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/guest/stats").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/guest/stats").header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/guest/stats").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(4));
        mvc.perform(get("/api/admin/guest/stats").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isOk());
    }

    @Test
    void anAdminWithoutThePermissionGets403FromTheService() throws Exception {
        when(svc.stats(any())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the VIEW_REPORTS permission"));
        mvc.perform(get("/api/admin/guest/stats").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
    }

    @Test
    void wrongMethodsAreRejected() throws Exception {
        mvc.perform(get("/api/guest/sessions")).andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/api/admin/guest/stats").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isMethodNotAllowed());
    }
}
