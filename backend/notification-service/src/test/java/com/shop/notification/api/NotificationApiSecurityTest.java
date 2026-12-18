package com.shop.notification.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.notification.config.Config;
import com.shop.notification.domain.Entities.Template;
import com.shop.notification.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Everyone signed in has an inbox; only admins reach templates, history and stats. Real filter chain, mocked service. */
@WebMvcTest(NotificationController.class)
@Import(Config.class)
@TestPropertySource(properties = {"app.jwt-secret=" + NotificationApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=internal-key-0123456789", "app.authz-url=http://127.0.0.1:1",
        "app.identity-url=http://127.0.0.1:1", "app.customer-url=http://127.0.0.1:1", "app.seller-url=http://127.0.0.1:1", "app.order-url=http://127.0.0.1:1", "app.mail-from=no-reply@shop.local", "app.app-base-url=http://app.test"})
class NotificationApiSecurityTest {
    static final String SECRET = "notification-web-secret-notification-web-1234";
    static final String JSON = MediaType.APPLICATION_JSON_VALUE;
    static final UUID ID = UUID.randomUUID();

    @Autowired MockMvc mvc;
    @MockitoBean NotificationService svc;

    private static String bearer(String type, String... roles) { return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles)); }
    private static final String VALID_TEMPLATE = "{\"subject\":\"Order {{orderNumber}} placed\",\"body\":\"Thank you for order {{orderNumber}}\",\"status\":\"ACTIVE\"}";

    private static final List<String[]> USER_ROUTES = List.of(new String[]{"GET", "/api/notifications"}, new String[]{"GET", "/api/notifications/unread-count"},
            new String[]{"POST", "/api/notifications/" + ID + "/read"}, new String[]{"POST", "/api/notifications/read-all"});
    private static final List<String[]> ADMIN_ROUTES = List.of(new String[]{"GET", "/api/admin/notifications/templates"}, new String[]{"PUT", "/api/admin/notifications/templates/" + ID},
            new String[]{"GET", "/api/admin/notifications/history"}, new String[]{"GET", "/api/admin/notifications/stats"});

    private MockHttpServletRequestBuilder req(String method, String path, String token) {
        MockHttpServletRequestBuilder b = switch (method) { case "POST" -> post(path); case "PUT" -> put(path); default -> get(path); };
        b.contentType(JSON).content(method.equals("PUT") ? VALID_TEMPLATE : "{}");
        return token == null ? b : b.header("Authorization", token);
    }
    private static List<String[]> all() { List<String[]> l = new ArrayList<>(USER_ROUTES); l.addAll(ADMIN_ROUTES); return l; }

    @Test
    void everyRouteRejectsAnonymousExpiredForgedAndGarbageTokens() throws Exception {
        String expired = "Bearer " + new JwtService(SECRET, -5).issue(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
        String forged = "Bearer " + new JwtService("another-secret-another-secret-another-1", 600).issue(UUID.randomUUID(), "SUPER_ADMIN", List.of("SUPER_ADMIN"));
        for (String[] r : all()) {
            mvc.perform(req(r[0], r[1], null)).andExpect(status().isUnauthorized());
            mvc.perform(req(r[0], r[1], expired)).andExpect(status().isUnauthorized());
            mvc.perform(req(r[0], r[1], forged)).andExpect(status().isUnauthorized());
            mvc.perform(req(r[0], r[1], "Bearer junk")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void customersAndSellersCannotUseTheAdminRoutes() throws Exception {
        for (String[] r : ADMIN_ROUTES) {
            mvc.perform(req(r[0], r[1], bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
            mvc.perform(req(r[0], r[1], bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(svc);
    }

    @Test
    void everyKindOfSignedInUserHasAnInbox() throws Exception {
        when(svc.unread(any())).thenReturn(3L);
        for (String t : List.of("CUSTOMER", "SELLER", "ADMIN", "SUPER_ADMIN"))
            mvc.perform(get("/api/notifications/unread-count").header("Authorization", bearer(t, t))).andExpect(status().isOk()).andExpect(jsonPath("$.unread").value(3));
    }

    @Test
    void anAdminJwtDoesNotOpenInternalRoutesButTheInternalKeyDoes() throws Exception {
        mvc.perform(get("/api/internal/anything").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/internal/anything").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isForbidden());
        // past security, and the service has no such route
        mvc.perform(get("/api/internal/anything").header("X-Internal-Key", "internal-key-0123456789")).andExpect(status().isNotFound());
        mvc.perform(get("/api/internal/anything").header("X-Internal-Key", "wrong-key-wrong-key")).andExpect(status().isUnauthorized());
        // the internal key only counts under /api/internal/: on a user route the caller is simply unauthenticated
        mvc.perform(get("/api/notifications").header("X-Internal-Key", "internal-key-0123456789")).andExpect(status().isUnauthorized());
    }

    @Test
    void healthIsOpenWithoutAToken() throws Exception {
        // no actuator in the slice, so the request passes security and reaches "no handler"
        mvc.perform(get("/actuator/health")).andExpect(status().isNotFound());
        mvc.perform(get("/api/unknown-route")).andExpect(status().isUnauthorized());
    }

    // ---- inbox ----

    @Test
    void theInboxUsesItsPagingDefaultsAndTheTokenIdentity() throws Exception {
        UUID me = UUID.randomUUID();
        when(svc.inbox(any(), anyBoolean(), anyInt(), anyInt())).thenReturn(new NotificationService.PageResult<>(List.of(), 0, 15, 0, 0));
        mvc.perform(get("/api/notifications").param("userId", UUID.randomUUID().toString()).header("Authorization", "Bearer " + new JwtService(SECRET, 600).issue(me, "CUSTOMER", List.of("CUSTOMER"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.size").value(15));
        verify(svc).inbox(org.mockito.ArgumentMatchers.argThat(u -> u.userId().equals(me)), eq(false), eq(0), eq(15));
        mvc.perform(get("/api/notifications").param("unread", "true").param("page", "2").param("size", "5").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isOk());
        verify(svc).inbox(any(), eq(true), eq(2), eq(5));
    }

    @Test
    void malformedInboxParametersAre400() throws Exception {
        String t = bearer("CUSTOMER", "CUSTOMER");
        mvc.perform(get("/api/notifications").param("page", "abc").header("Authorization", t)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get("/api/notifications").param("size", "1.5").header("Authorization", t)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/notifications").param("unread", "maybe").header("Authorization", t)).andExpect(status().isBadRequest());
    }

    @Test
    void markingOneReadIs204AndAnUnknownOrForeignNotificationIs404() throws Exception {
        String t = bearer("CUSTOMER", "CUSTOMER");
        mvc.perform(post("/api/notifications/" + ID + "/read").header("Authorization", t)).andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(svc).read(any(), eq(ID));
        doThrow(ApiException.notFound("NOTIFICATION_NOT_FOUND", "Notification not found")).when(svc).read(any(), eq(UUID.fromString("00000000-0000-0000-0000-000000000001")));
        mvc.perform(post("/api/notifications/00000000-0000-0000-0000-000000000001/read").header("Authorization", t)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
    }

    @Test
    void anInvalidNotificationIdIs400NotA500() throws Exception {
        mvc.perform(post("/api/notifications/not-a-uuid/read").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        verifyNoInteractions(svc);
    }

    @Test
    void readAllReportsHowManyWereMarked() throws Exception {
        when(svc.readAll(any())).thenReturn(7);
        mvc.perform(post("/api/notifications/read-all").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isOk()).andExpect(jsonPath("$.marked").value(7));
    }

    @Test
    void wrongHttpMethodsAreRejected() throws Exception {
        String t = bearer("CUSTOMER", "CUSTOMER");
        mvc.perform(post("/api/notifications").header("Authorization", t).contentType(JSON).content("{}")).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/api/notifications/read-all").header("Authorization", t)).andExpect(status().isMethodNotAllowed());
        mvc.perform(delete("/api/notifications/" + ID + "/read").header("Authorization", t)).andExpect(status().isMethodNotAllowed());
        mvc.perform(delete("/api/notifications/" + ID).header("Authorization", t)).andExpect(status().isNotFound());   // no such route at all
    }

    // ---- admin ----

    @Test
    void templateBodiesAreValidated() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        for (String bad : List.of("{}", "{\"subject\":\"ab\",\"body\":\"long enough\",\"status\":\"ACTIVE\"}", "{\"subject\":\"fine subject\",\"body\":\"ab\",\"status\":\"ACTIVE\"}",
                "{\"subject\":\"" + "s".repeat(151) + "\",\"body\":\"long enough\",\"status\":\"ACTIVE\"}", "{\"subject\":\"fine subject\",\"body\":\"" + "b".repeat(2001) + "\",\"status\":\"ACTIVE\"}",
                "{\"subject\":\"fine subject\",\"body\":\"long enough\",\"status\":\"DELETED\"}", "{\"subject\":\"fine subject\",\"body\":\"long enough\",\"status\":\"active\"}", "{\"subject\":\"fine subject\",\"body\":\"long enough\"}",
                "{\"subject\":\"   \",\"body\":\"long enough\",\"status\":\"ACTIVE\"}", "not json"))
            mvc.perform(put("/api/admin/notifications/templates/" + ID).header("Authorization", a).contentType(JSON).content(bad)).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
    }

    @Test
    void templateLengthBoundariesAreAccepted() throws Exception {
        when(svc.updateTemplate(any(), any(), any(), any(), any())).thenReturn(new Template());
        String a = bearer("ADMIN", "ADMIN");
        for (String body : List.of("{\"subject\":\"abc\",\"body\":\"abc\",\"status\":\"INACTIVE\"}", "{\"subject\":\"" + "s".repeat(150) + "\",\"body\":\"" + "b".repeat(2000) + "\",\"status\":\"ACTIVE\"}"))
            mvc.perform(put("/api/admin/notifications/templates/" + ID).header("Authorization", a).contentType(JSON).content(body)).andExpect(status().isOk());
    }

    @Test
    void anUnknownPlaceholderOrTemplateOrAMissingPermissionMapToTheirCodes() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        when(svc.updateTemplate(any(), eq(ID), any(), any(), any())).thenThrow(ApiException.badRequest("UNKNOWN_PLACEHOLDER", "{{secret}} is not available"));
        mvc.perform(put("/api/admin/notifications/templates/" + ID).header("Authorization", a).contentType(JSON).content(VALID_TEMPLATE)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("UNKNOWN_PLACEHOLDER"));
        UUID other = UUID.randomUUID();
        when(svc.updateTemplate(any(), eq(other), any(), any(), any())).thenThrow(ApiException.notFound("TEMPLATE_NOT_FOUND", "Template not found"));
        mvc.perform(put("/api/admin/notifications/templates/" + other).header("Authorization", a).contentType(JSON).content(VALID_TEMPLATE)).andExpect(status().isNotFound());
        when(svc.templates(any())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_PLATFORM_CONFIG permission"));
        mvc.perform(get("/api/admin/notifications/templates").header("Authorization", a)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
        mvc.perform(put("/api/admin/notifications/templates/nope").header("Authorization", a).contentType(JSON).content(VALID_TEMPLATE)).andExpect(status().isBadRequest());
    }

    @Test
    void historyPassesItsFiltersAndDefaults() throws Exception {
        when(svc.history(any(), any(), any(), anyInt(), anyInt())).thenReturn(new NotificationService.PageResult<>(List.of(), 0, 15, 0, 0));
        String a = bearer("SUPER_ADMIN", "SUPER_ADMIN");
        mvc.perform(get("/api/admin/notifications/history").header("Authorization", a)).andExpect(status().isOk());
        verify(svc).history(any(), isNull(), isNull(), eq(0), eq(15));
        mvc.perform(get("/api/admin/notifications/history").param("channel", "EMAIL").param("status", "FAILED").param("page", "1").param("size", "50").header("Authorization", a)).andExpect(status().isOk());
        verify(svc).history(any(), eq("EMAIL"), eq("FAILED"), eq(1), eq(50));
    }

    @Test
    void statsAreReturnedAsJson() throws Exception {
        when(svc.stats(any())).thenReturn(Map.of("emailsSent", 4L, "emailsFailed", 1L, "inAppUnread", 2L, "inAppRead", 9L));
        mvc.perform(get("/api/admin/notifications/stats").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.emailsSent").value(4)).andExpect(jsonPath("$.emailsFailed").value(1)).andExpect(jsonPath("$.inAppUnread").value(2)).andExpect(jsonPath("$.inAppRead").value(9));
    }
}
