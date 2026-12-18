package com.shop.support.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.support.config.Config;
import com.shop.support.service.ContentService;
import com.shop.support.service.SupportService;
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
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Customers and sellers reach only their own tickets under their own prefix; staff routes need an admin; storefront content is public and read-only. */
@WebMvcTest({SupportController.class, ContentController.class})
@Import(Config.class)
@TestPropertySource(properties = {"app.jwt-secret=" + SupportApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=internal-key-0123456789",
        "app.authz-url=http://127.0.0.1:1", "app.order-url=http://127.0.0.1:1", "app.pricing-url=http://127.0.0.1:1", "app.customer-url=http://127.0.0.1:1"})
class SupportApiSecurityTest {
    static final String SECRET = "support-test-secret-support-test-secret-12";
    static final String JSON = MediaType.APPLICATION_JSON_VALUE;

    @Autowired MockMvc mvc;
    @MockitoBean SupportService support;
    @MockitoBean ContentService content;

    private static String bearer(String type, String... roles) { return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles)); }
    private static final String TICKET = "{\"category\":\"ORDER\",\"subject\":\"Parcel is late\",\"message\":\"It has not arrived yet.\"}";

    // ---- who may use which prefix ----

    @Test
    void ticketRoutesRequireTheMatchingRole() throws Exception {
        UUID id = UUID.randomUUID();
        for (String p : List.of("/api/customer/support/tickets", "/api/customer/support/categories", "/api/customer/support/tickets/" + id)) {
            mvc.perform(get(p)).andExpect(status().isUnauthorized());
            mvc.perform(get(p).header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
            mvc.perform(get(p).header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden());
        }
        for (String p : List.of("/api/seller/support/tickets", "/api/seller/support/categories", "/api/seller/support/tickets/" + id)) {
            mvc.perform(get(p)).andExpect(status().isUnauthorized());
            mvc.perform(get(p).header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/customer/support/tickets").header("Authorization", bearer("SELLER", "SELLER")).contentType(JSON).content(TICKET)).andExpect(status().isForbidden());
        verifyNoInteractions(support);
    }

    @Test
    void badTokensAreUnauthorized() throws Exception {
        String expired = "Bearer " + new JwtService(SECRET, -5).issue(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
        String forged = "Bearer " + new JwtService("another-secret-another-secret-another-1", 600).issue(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
        for (String h : List.of(expired, forged, "Bearer junk")) mvc.perform(get("/api/customer/support/tickets").header("Authorization", h)).andExpect(status().isUnauthorized());
        verifyNoInteractions(support);
    }

    @Test
    void theTicketIsAlwaysCreatedForTheSignedInUser() throws Exception {
        UUID me = UUID.randomUUID();
        var view = new SupportService.View(null, List.of(), List.of(), List.of());
        when(support.create(any(), eq("ORDER"), eq("Parcel is late"), eq("It has not arrived yet."), any())).thenReturn(view);
        mvc.perform(post("/api/customer/support/tickets").header("Authorization", "Bearer " + new JwtService(SECRET, 600).issue(me, "CUSTOMER", List.of("CUSTOMER"))).contentType(JSON)
                .content("{\"category\":\"ORDER\",\"subject\":\"Parcel is late\",\"message\":\"It has not arrived yet.\",\"userId\":\"" + UUID.randomUUID() + "\"}")).andExpect(status().isCreated());
        verify(support).create(org.mockito.ArgumentMatchers.argThat(u -> u.userId().equals(me) && u.userType().equals("CUSTOMER")), eq("ORDER"), any(), any(), any());
    }

    @Test
    void sellersUseTheirOwnPrefixForTheSameOperations() throws Exception {
        when(support.categories(any())).thenReturn(List.of(new SupportService.Category("SETTLE", "Settlement or payout", "SELLER")));
        mvc.perform(get("/api/seller/support/categories").header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].code").value("SETTLE"));
    }

    // ---- ticket body validation ----

    @Test
    void ticketBodiesAreValidated() throws Exception {
        String c = bearer("CUSTOMER", "CUSTOMER");
        for (String body : List.of("{}", "{\"category\":\"\",\"subject\":\"Parcel is late\",\"message\":\"Long enough message\"}", "{\"category\":\"1BAD\",\"subject\":\"Parcel is late\",\"message\":\"Long enough message\"}",
                "{\"category\":\"ORDER\",\"subject\":\"abcd\",\"message\":\"Long enough message\"}", "{\"category\":\"ORDER\",\"subject\":\"" + "s".repeat(151) + "\",\"message\":\"Long enough message\"}",
                "{\"category\":\"ORDER\",\"subject\":\"Parcel is late\",\"message\":\"too short\"}", "{\"category\":\"ORDER\",\"subject\":\"Parcel is late\",\"message\":\"" + "m".repeat(4001) + "\"}",
                "{\"category\":\"ORDER\",\"subject\":\"Parcel is late\",\"message\":\"Long enough message\",\"orderNumber\":\"" + "o".repeat(31) + "\"}"))
            mvc.perform(post("/api/customer/support/tickets").header("Authorization", c).contentType(JSON).content(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(support);
    }

    @Test
    void ticketBodyBoundariesAreAccepted() throws Exception {
        when(support.create(any(), any(), any(), any(), any())).thenReturn(new SupportService.View(null, List.of(), List.of(), List.of()));
        mvc.perform(post("/api/customer/support/tickets").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(JSON)
                .content("{\"category\":\"OTHER\",\"subject\":\"" + "s".repeat(150) + "\",\"message\":\"" + "m".repeat(4000) + "\",\"orderNumber\":\"" + "o".repeat(30) + "\"}")).andExpect(status().isCreated());
        mvc.perform(post("/api/customer/support/tickets").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(JSON)
                .content("{\"category\":\"OT\",\"subject\":\"12345\",\"message\":\"1234567890\"}")).andExpect(status().isCreated());
    }

    @Test
    void replyBodiesAndTicketIdsAreValidated() throws Exception {
        String c = bearer("CUSTOMER", "CUSTOMER");
        mvc.perform(post("/api/customer/support/tickets/" + UUID.randomUUID() + "/messages").header("Authorization", c).contentType(JSON).content("{\"body\":\"x\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/customer/support/tickets/" + UUID.randomUUID() + "/messages").header("Authorization", c).contentType(JSON).content("{\"body\":\"" + "b".repeat(4001) + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/customer/support/tickets/not-a-uuid/messages").header("Authorization", c).contentType(JSON).content("{\"body\":\"hello\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get("/api/customer/support/tickets/not-a-uuid").header("Authorization", c)).andExpect(status().isBadRequest());
        verifyNoInteractions(support);
    }

    @Test
    void someoneElsesTicketIs404AndAClosedOneIs409() throws Exception {
        UUID id = UUID.randomUUID();
        when(support.getMine(any(), eq(id))).thenThrow(ApiException.notFound("TICKET_NOT_FOUND", "Ticket not found"));
        when(support.reply(any(), eq(id), any())).thenThrow(ApiException.conflict("TICKET_CLOSED", "This ticket is closed. Please open a new one."));
        mvc.perform(get("/api/customer/support/tickets/" + id).header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"));
        mvc.perform(post("/api/customer/support/tickets/" + id + "/messages").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(JSON).content("{\"body\":\"hello again\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TICKET_CLOSED"));
    }

    @Test
    void ticketPagingDefaultsAndPassThrough() throws Exception {
        when(support.mine(any(), any(), anyInt(), anyInt())).thenReturn(new SupportService.PageResult<>(List.of(), 0, 10, 0, 0));
        mvc.perform(get("/api/customer/support/tickets").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        verify(support).mine(any(), isNull(), eq(0), eq(10));
        mvc.perform(get("/api/customer/support/tickets").param("status", "OPEN").param("page", "2").param("size", "5").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isOk());
        verify(support).mine(any(), eq("OPEN"), eq(2), eq(5));
        mvc.perform(get("/api/customer/support/tickets").param("page", "x").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isBadRequest());
    }

    // ---- staff ----

    @Test
    void staffRoutesNeedAnAdminAndCustomersAreRefused() throws Exception {
        UUID id = UUID.randomUUID();
        for (String p : List.of("/api/admin/support/tickets", "/api/admin/support/stats", "/api/admin/support/categories", "/api/admin/support/tickets/" + id)) {
            mvc.perform(get(p)).andExpect(status().isUnauthorized());
            mvc.perform(get(p).header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
            mvc.perform(get(p).header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
        }
        mvc.perform(put("/api/admin/support/tickets/" + id + "/status").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(JSON).content("{\"status\":\"RESOLVED\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/support/tickets/" + id + "/assign").header("Authorization", bearer("SELLER", "SELLER")).contentType(JSON).content("{}")).andExpect(status().isForbidden());
        verifyNoInteractions(support);
    }

    @Test
    void staffStatusAndPriorityValuesAreRestrictedToTheKnownSets() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        UUID id = UUID.randomUUID();
        when(support.setStatus(any(), eq(id), any())).thenReturn(new SupportService.View(null, List.of(), List.of(), List.of()));
        when(support.setPriority(any(), eq(id), any())).thenReturn(new SupportService.View(null, List.of(), List.of(), List.of()));
        for (String s : List.of("OPEN", "IN_PROGRESS", "WAITING_CUSTOMER", "RESOLVED", "CLOSED")) mvc.perform(put("/api/admin/support/tickets/" + id + "/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"" + s + "\"}")).andExpect(status().isOk());
        for (String s : List.of("DONE", "open", "", "RESOLVED ")) mvc.perform(put("/api/admin/support/tickets/" + id + "/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"" + s + "\"}")).andExpect(status().isBadRequest());
        for (String p : List.of("LOW", "NORMAL", "HIGH", "URGENT")) mvc.perform(put("/api/admin/support/tickets/" + id + "/priority").header("Authorization", a).contentType(JSON).content("{\"priority\":\"" + p + "\"}")).andExpect(status().isOk());
        for (String p : List.of("CRITICAL", "high", "")) mvc.perform(put("/api/admin/support/tickets/" + id + "/priority").header("Authorization", a).contentType(JSON).content("{\"priority\":\"" + p + "\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void assignmentAndStaffRepliesAreBoundAndLimited() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        UUID id = UUID.randomUUID(), to = UUID.randomUUID();
        when(support.assign(any(), eq(id), eq(to), eq("take this"))).thenReturn(new SupportService.View(null, List.of(), List.of(), List.of()));
        when(support.staffReply(any(), eq(id), eq("Working on it"), eq(true))).thenReturn(new SupportService.View(null, List.of(), List.of(), List.of()));
        mvc.perform(post("/api/admin/support/tickets/" + id + "/assign").header("Authorization", a).contentType(JSON).content("{\"assignTo\":\"" + to + "\",\"note\":\"take this\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/admin/support/tickets/" + id + "/assign").header("Authorization", a).contentType(JSON).content("{\"assignTo\":\"not-a-uuid\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/support/tickets/" + id + "/assign").header("Authorization", a).contentType(JSON).content("{\"note\":\"" + "n".repeat(201) + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/support/tickets/" + id + "/messages").header("Authorization", a).contentType(JSON).content("{\"body\":\"Working on it\",\"internal\":true}")).andExpect(status().isOk());
        mvc.perform(post("/api/admin/support/tickets/" + id + "/messages").header("Authorization", a).contentType(JSON).content("{\"body\":\"\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void staffWithoutThePermissionGet403FromTheService() throws Exception {
        when(support.stats(any())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_RETURNS permission"));
        mvc.perform(get("/api/admin/support/stats").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
    }

    @Test
    void theStaffQueueBindsItsFilters() throws Exception {
        when(support.staffList(any(), any(), any(), any(), any(), anyInt(), anyInt())).thenReturn(new SupportService.PageResult<>(List.of(), 0, 20, 0, 0));
        mvc.perform(get("/api/admin/support/tickets").param("status", "OPEN").param("category", "PAYMENT").param("assigned", "me").param("q", "refund").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isOk());
        verify(support).staffList(any(), eq("OPEN"), eq("PAYMENT"), eq("me"), eq("refund"), anyInt(), anyInt());
    }

    // ---- content ----

    @Test
    void storefrontContentIsPublicReadOnlyAndCacheable() throws Exception {
        when(content.publicPages()).thenReturn(List.of());
        when(content.liveBanners("HOME_HERO")).thenReturn(List.of());
        when(content.liveCampaigns()).thenReturn(List.of());
        mvc.perform(get("/api/content/pages")).andExpect(status().isOk()).andExpect(header().string("Cache-Control", org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("max-age=30"), org.hamcrest.Matchers.containsString("public"))));
        mvc.perform(get("/api/content/banners").param("placement", "HOME_HERO")).andExpect(status().isOk());
        mvc.perform(get("/api/content/campaigns")).andExpect(status().isOk());
        mvc.perform(post("/api/content/pages")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/content/pages/about")).andExpect(status().isUnauthorized());
    }

    @Test
    void anUnpublishedPageIs404ForVisitors() throws Exception {
        when(content.publicPage("secret-draft")).thenThrow(ApiException.notFound("PAGE_NOT_FOUND", "Page not found"));
        mvc.perform(get("/api/content/pages/secret-draft")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAGE_NOT_FOUND"));
    }

    @Test
    void contentManagementNeedsAnAdmin() throws Exception {
        UUID id = UUID.randomUUID();
        String page = "{\"slug\":\"new-page\",\"title\":\"New page\",\"body\":\"Body text long enough\"}";
        mvc.perform(post("/api/admin/content/pages").contentType(JSON).content(page)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/content/pages").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(JSON).content(page)).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/content/pages/" + id + "/status").header("Authorization", bearer("SELLER", "SELLER")).contentType(JSON).content("{\"status\":\"PUBLISHED\"}")).andExpect(status().isForbidden());
        verifyNoInteractions(content);
    }

    @Test
    void pageBodiesFollowTheSlugAndLengthRules() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        when(content.createPage(any(), any(), any(), any())).thenReturn(null);
        for (String slug : List.of("A", "Upper-Case", "-leading", "has_underscore", "x", "has space", "s".repeat(61)))
            mvc.perform(post("/api/admin/content/pages").header("Authorization", a).contentType(JSON).content("{\"slug\":\"" + slug + "\",\"title\":\"Valid title\",\"body\":\"Body long enough\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/content/pages").header("Authorization", a).contentType(JSON).content("{\"slug\":\"ok-slug\",\"title\":\"T\",\"body\":\"Body long enough\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/content/pages").header("Authorization", a).contentType(JSON).content("{\"slug\":\"ok-slug\",\"title\":\"Valid title\",\"body\":\"short\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/content/pages").header("Authorization", a).contentType(JSON).content("{\"slug\":\"ok-slug\",\"title\":\"Valid title\",\"body\":\"" + "b".repeat(20001) + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/content/pages").header("Authorization", a).contentType(JSON).content("{\"slug\":\"ok\",\"title\":\"Valid title\",\"body\":\"" + "b".repeat(20000) + "\"}")).andExpect(status().isCreated());
    }

    @Test
    void duplicateSlugsAre409() throws Exception {
        when(content.createPage(any(), eq("about"), any(), any())).thenThrow(ApiException.conflict("SLUG_EXISTS", "A page with this address already exists"));
        mvc.perform(post("/api/admin/content/pages").header("Authorization", bearer("ADMIN", "ADMIN")).contentType(JSON).content("{\"slug\":\"about\",\"title\":\"About\",\"body\":\"Body long enough\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SLUG_EXISTS"));
    }

    @Test
    void bannerAndCampaignBodiesAreValidated() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        String ok = "{\"title\":\"Big sale\",\"placement\":\"HOME_HERO\",\"sortOrder\":5}";
        when(content.createBanner(any(), any(), any(), any(), any(), any(), any(), any(), anyInt())).thenReturn(null);
        mvc.perform(post("/api/admin/content/banners").header("Authorization", a).contentType(JSON).content(ok)).andExpect(status().isCreated());
        for (String bad : List.of("{\"title\":\"Big sale\",\"placement\":\"SIDEBAR\"}", "{\"title\":\"B\",\"placement\":\"HOME_HERO\"}", "{\"title\":\"Big sale\",\"placement\":\"HOME_HERO\",\"sortOrder\":1001}",
                "{\"title\":\"Big sale\",\"placement\":\"HOME_HERO\",\"sortOrder\":-1}", "{\"title\":\"Big sale\",\"placement\":\"HOME_HERO\",\"imageUrl\":\"" + "u".repeat(301) + "\"}", "{\"title\":\"Big sale\",\"placement\":\"HOME_HERO\",\"startsAt\":\"yesterday\"}"))
            mvc.perform(post("/api/admin/content/banners").header("Authorization", a).contentType(JSON).content(bad)).andExpect(status().isBadRequest());
        List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 25; i++) ids.add("\"00000000-0000-0000-0013-" + String.format("%012d", i) + "\"");
        mvc.perform(post("/api/admin/content/campaigns").header("Authorization", a).contentType(JSON).content("{\"name\":\"Summer\",\"productIds\":[" + String.join(",", ids) + "]}")).andExpect(status().isBadRequest());
        when(content.createCampaign(any(), any(), any(), any(), any(), any())).thenReturn(null);
        mvc.perform(post("/api/admin/content/campaigns").header("Authorization", a).contentType(JSON).content("{\"name\":\"Summer\",\"productIds\":[" + String.join(",", ids.subList(0, 24)) + "]}")).andExpect(status().isCreated());
    }

    @Test
    void historyOnlyAcceptsKnownEntityTypesAndValidIds() throws Exception {
        String a = bearer("ADMIN", "ADMIN");
        UUID id = UUID.randomUUID();
        when(content.history(any(), eq("PAGE"), eq(id))).thenReturn(List.of(new ContentService.Event("CREATED", "u", null, java.time.Instant.parse("2026-01-01T00:00:00Z"))));
        mvc.perform(get("/api/admin/content/pages/" + id + "/history").header("Authorization", a)).andExpect(status().isOk()).andExpect(jsonPath("$[0].action").value("CREATED"));
        mvc.perform(get("/api/admin/content/users/" + id + "/history").header("Authorization", a)).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/admin/content/pages/not-a-uuid/history").header("Authorization", a)).andExpect(status().isBadRequest());
        verify(content, never()).history(any(), eq("USERS"), any());
    }
}
