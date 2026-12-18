package com.shop.loyalty.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.loyalty.config.Config;
import com.shop.loyalty.service.LoyaltyService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Customers manage only their own points; admins run the programme. Real filter chain and validation, mocked service. */
@WebMvcTest(LoyaltyController.class)
@Import(Config.class)
@TestPropertySource(properties = {"app.jwt-secret=" + LoyaltyApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=internal-key-0123456789", "app.authz-url=http://127.0.0.1:1",
        "app.order-url=http://127.0.0.1:1", "app.pricing-url=http://127.0.0.1:1", "app.customer-url=http://127.0.0.1:1"})
class LoyaltyApiSecurityTest {
    static final String SECRET = "loyalty-web-secret-loyalty-web-secret-1234";
    static final String JSON = MediaType.APPLICATION_JSON_VALUE;
    static final UUID ID = UUID.randomUUID(), REWARD = UUID.randomUUID();
    static final String KEY = "idem-key-12345";

    @Autowired MockMvc mvc;
    @MockitoBean LoyaltyService svc;

    private static String bearer(String type, String... roles) { return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles)); }
    private static String customer() { return bearer("CUSTOMER", "CUSTOMER"); }
    private static String admin() { return bearer("ADMIN", "ADMIN"); }

    private static final String REWARD_BODY = "{\"name\":\"Rs 75 off\",\"description\":\"A coupon\",\"pointsCost\":750,\"value\":75.00,\"validDays\":30}";
    private static final String ADJUST_BODY = "{\"userId\":\"" + ID + "\",\"points\":50,\"reason\":\"Goodwill gesture\"}";

    private static final List<String[]> CUSTOMER_ROUTES = List.of(new String[]{"GET", "/api/customer/loyalty"}, new String[]{"GET", "/api/customer/loyalty/transactions"}, new String[]{"GET", "/api/customer/loyalty/rules"},
            new String[]{"GET", "/api/customer/loyalty/rewards"}, new String[]{"POST", "/api/customer/loyalty/redeem"});
    private static final List<String[]> ADMIN_ROUTES = List.of(new String[]{"GET", "/api/admin/loyalty/rules"}, new String[]{"GET", "/api/admin/loyalty/stats"}, new String[]{"GET", "/api/admin/loyalty/accounts"},
            new String[]{"GET", "/api/admin/loyalty/accounts/" + ID}, new String[]{"POST", "/api/admin/loyalty/adjust"}, new String[]{"GET", "/api/admin/loyalty/rewards"},
            new String[]{"POST", "/api/admin/loyalty/rewards"}, new String[]{"PUT", "/api/admin/loyalty/rewards/" + ID + "/status"});

    private MockHttpServletRequestBuilder req(String method, String path, String token) {
        MockHttpServletRequestBuilder b = switch (method) { case "POST" -> post(path); case "PUT" -> put(path); default -> get(path); };
        b.contentType(JSON).content("{}");
        return token == null ? b : b.header("Authorization", token);
    }
    private static List<String[]> all() { List<String[]> l = new ArrayList<>(CUSTOMER_ROUTES); l.addAll(ADMIN_ROUTES); return l; }

    @Test
    void everyRouteRejectsAnonymousExpiredForgedAndGarbageTokens() throws Exception {
        String expired = "Bearer " + new JwtService(SECRET, -5).issue(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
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
    void adminsAndSellersCannotUseTheCustomerLoyaltyRoutes() throws Exception {
        for (String[] r : CUSTOMER_ROUTES) for (String t : List.of(admin(), bearer("SUPER_ADMIN", "SUPER_ADMIN"), bearer("SELLER", "SELLER")))
            mvc.perform(req(r[0], r[1], t)).andExpect(status().isForbidden());
        verifyNoInteractions(svc);
    }

    @Test
    void customersAndSellersCannotUseTheAdminRoutes() throws Exception {
        for (String[] r : ADMIN_ROUTES) for (String t : List.of(customer(), bearer("SELLER", "SELLER")))
            mvc.perform(req(r[0], r[1], t)).andExpect(status().isForbidden());
        verifyNoInteractions(svc);
    }

    @Test
    void theInternalKeyDoesNotOpenUserRoutes() throws Exception {
        mvc.perform(get("/api/customer/loyalty").header("X-Internal-Key", "internal-key-0123456789")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/loyalty/stats").header("X-Internal-Key", "internal-key-0123456789")).andExpect(status().isUnauthorized());
    }

    // ---- customer ----

    @Test
    void aCustomerOnlyEverSeesTheAccountOfTheirOwnToken() throws Exception {
        UUID me = UUID.randomUUID();
        when(svc.account(me)).thenReturn(new LoyaltyService.Account(UUID.randomUUID(), me, 120, 300, "ACTIVE", "BRONZE", 20, 0, null, "SILVER", 700));
        mvc.perform(get("/api/customer/loyalty").param("userId", UUID.randomUUID().toString()).header("Authorization", "Bearer " + new JwtService(SECRET, 600).issue(me, "CUSTOMER", List.of("CUSTOMER"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pointsBalance").value(120)).andExpect(jsonPath("$.tier").value("BRONZE")).andExpect(jsonPath("$.pointsToNextTier").value(700)).andExpect(jsonPath("$.userId").value(me.toString()));
        verify(svc).account(me);
        verify(svc, never()).account(argNot(me));
    }
    private static UUID argNot(UUID me) { return org.mockito.ArgumentMatchers.argThat(x -> !x.equals(me)); }

    @Test
    void transactionsUseDefaultsAndPassFilters() throws Exception {
        when(svc.transactions(any(), any(), anyInt(), anyInt())).thenReturn(new LoyaltyService.PageResult<>(List.of(), 0, 15, 0, 0));
        mvc.perform(get("/api/customer/loyalty/transactions").header("Authorization", customer())).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        verify(svc).transactions(any(), isNull(), eq(0), eq(15));
        mvc.perform(get("/api/customer/loyalty/transactions").param("type", "EARN").param("page", "2").param("size", "5").header("Authorization", customer())).andExpect(status().isOk());
        verify(svc).transactions(any(), eq("EARN"), eq(2), eq(5));
        mvc.perform(get("/api/customer/loyalty/transactions").param("page", "x").header("Authorization", customer())).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void theRulesAndActiveRewardsAreReadable() throws Exception {
        when(svc.rules()).thenReturn(Map.of("pointsPer100", 5, "holdDays", 7, "expiryDays", 365, "silverAt", 1000, "goldAt", 5000));
        when(svc.rewards(true)).thenReturn(List.of(new LoyaltyService.Reward(REWARD, "Rs 50 off", "desc", 500, "COUPON_FIXED", new BigDecimal("50.00"), 30, "ACTIVE")));
        mvc.perform(get("/api/customer/loyalty/rules").header("Authorization", customer())).andExpect(status().isOk()).andExpect(jsonPath("$.pointsPer100").value(5)).andExpect(jsonPath("$.goldAt").value(5000));
        mvc.perform(get("/api/customer/loyalty/rewards").header("Authorization", customer())).andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("Rs 50 off")).andExpect(jsonPath("$[0].value").value(50.0));
    }

    @Test
    void redeemingNeedsAWellFormedIdempotencyKey() throws Exception {
        String body = "{\"rewardId\":\"" + REWARD + "\"}";
        for (String bad : List.of("short", "has space in it", "bad!chars!here", "x".repeat(61), "1234567"))
            mvc.perform(post("/api/customer/loyalty/redeem").header("Authorization", customer()).header("Idempotency-Key", bad).contentType(JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mvc.perform(post("/api/customer/loyalty/redeem").header("Authorization", customer()).contentType(JSON).content(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        verify(svc, never()).redeem(any(), any(), any());
    }

    @Test
    void keyLengthBoundariesAreAcceptedAndTheTokenUserIsTheOneCharged() throws Exception {
        UUID me = UUID.randomUUID();
        when(svc.redeem(any(), any(), any())).thenReturn(new LoyaltyService.Redemption(UUID.randomUUID(), "Rs 50 off", 500, "LOY000000001", new BigDecimal("50.00"), Instant.parse("2030-01-01T00:00:00Z"), 100));
        String token = "Bearer " + new JwtService(SECRET, 600).issue(me, "CUSTOMER", List.of("CUSTOMER"));
        for (String key : List.of("12345678", "A_b-c_d-" + "9".repeat(52)))
            mvc.perform(post("/api/customer/loyalty/redeem").header("Authorization", token).header("Idempotency-Key", key).contentType(JSON).content("{\"rewardId\":\"" + REWARD + "\",\"userId\":\"" + UUID.randomUUID() + "\"}"))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.couponCode").value("LOY000000001")).andExpect(jsonPath("$.newBalance").value(100));
        verify(svc).redeem(me, REWARD, "12345678");
        verify(svc).redeem(me, REWARD, "A_b-c_d-" + "9".repeat(52));
    }

    @Test
    void theRedeemBodyMustHaveAValidRewardId() throws Exception {
        for (String bad : List.of("{}", "{\"rewardId\":null}", "{\"rewardId\":\"not-a-uuid\"}", "{\"rewardId\":123}", "", "not json"))
            mvc.perform(post("/api/customer/loyalty/redeem").header("Authorization", customer()).header("Idempotency-Key", KEY).contentType(JSON).content(bad)).andExpect(status().isBadRequest());
        verify(svc, never()).redeem(any(), any(), any());
    }

    @Test
    void redemptionFailuresMapToTheirStatusCodes() throws Exception {
        String body = "{\"rewardId\":\"" + REWARD + "\"}";
        when(svc.redeem(any(), any(), any())).thenThrow(ApiException.conflict("INSUFFICIENT_POINTS", "You need 500 points for this reward"));
        mvc.perform(post("/api/customer/loyalty/redeem").header("Authorization", customer()).header("Idempotency-Key", KEY).contentType(JSON).content(body)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_POINTS"));
        doThrow(ApiException.notFound("REWARD_NOT_FOUND", "Reward not found")).when(svc).redeem(any(), any(), any());
        mvc.perform(post("/api/customer/loyalty/redeem").header("Authorization", customer()).header("Idempotency-Key", KEY).contentType(JSON).content(body)).andExpect(status().isNotFound());
        doThrow(ApiException.conflict("REWARD_INACTIVE", "This reward is no longer available")).when(svc).redeem(any(), any(), any());
        mvc.perform(post("/api/customer/loyalty/redeem").header("Authorization", customer()).header("Idempotency-Key", KEY).contentType(JSON).content(body)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REWARD_INACTIVE"));
        doThrow(ApiException.conflict("IDEMPOTENCY_KEY_IN_USE", "This Idempotency-Key has already been used; send a new one")).when(svc).redeem(any(), any(), any());
        mvc.perform(post("/api/customer/loyalty/redeem").header("Authorization", customer()).header("Idempotency-Key", KEY).contentType(JSON).content(body)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_IN_USE"));
    }

    @Test
    void wrongHttpMethodsAreRejected() throws Exception {
        mvc.perform(put("/api/customer/loyalty/redeem").header("Authorization", customer()).contentType(JSON).content("{}")).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/api/customer/loyalty/redeem").header("Authorization", customer())).andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/api/customer/loyalty").header("Authorization", customer()).contentType(JSON).content("{}")).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/api/admin/loyalty/adjust").header("Authorization", admin())).andExpect(status().isMethodNotAllowed());
        mvc.perform(delete("/api/admin/loyalty/rewards/" + ID + "/status").header("Authorization", admin())).andExpect(status().isMethodNotAllowed());
    }

    // ---- admin ----

    @Test
    void adjustmentBodiesAreValidatedIncludingTheLimits() throws Exception {
        String a = admin();
        for (String bad : List.of("{}", "{\"points\":10,\"reason\":\"Goodwill gesture\"}", "{\"userId\":\"" + ID + "\",\"points\":100001,\"reason\":\"Goodwill gesture\"}", "{\"userId\":\"" + ID + "\",\"points\":-100001,\"reason\":\"Goodwill gesture\"}",
                "{\"userId\":\"" + ID + "\",\"points\":10,\"reason\":\"abcd\"}", "{\"userId\":\"" + ID + "\",\"points\":10,\"reason\":\"" + "r".repeat(201) + "\"}", "{\"userId\":\"" + ID + "\",\"points\":10,\"reason\":\"     \"}",
                "{\"userId\":\"nope\",\"points\":10,\"reason\":\"Goodwill gesture\"}", "{\"userId\":\"" + ID + "\",\"points\":\"ten\",\"reason\":\"Goodwill gesture\"}", "{\"userId\":\"" + ID + "\",\"reason\":\"Goodwill gesture\"}"))
            mvc.perform(post("/api/admin/loyalty/adjust").header("Authorization", a).contentType(JSON).content(bad)).andExpect(status().isBadRequest());
        verify(svc, never()).adjust(any(), any(), anyInt(), any());
    }

    @Test
    void aZeroAdjustmentIsRefusedButTheLimitsThemselvesAreAccepted() throws Exception {
        String a = admin();
        mvc.perform(post("/api/admin/loyalty/adjust").header("Authorization", a).contentType(JSON).content("{\"userId\":\"" + ID + "\",\"points\":0,\"reason\":\"Goodwill gesture\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("POINTS_ZERO"));
        when(svc.adjust(any(), any(), anyInt(), any())).thenReturn(new LoyaltyService.Account(ID, ID, 0, 0, "ACTIVE", "BRONZE", 0, 0, null, "SILVER", 1000));
        for (int p : new int[]{100000, -100000, 1, -1})
            mvc.perform(post("/api/admin/loyalty/adjust").header("Authorization", a).contentType(JSON).content("{\"userId\":\"" + ID + "\",\"points\":" + p + ",\"reason\":\"12345\"}")).andExpect(status().isOk());
        verify(svc).adjust(any(), eq(ID), eq(100000), eq("12345"));
    }

    @Test
    void adjustmentConflictsAndMissingPermissionAreReported() throws Exception {
        String a = admin();
        when(svc.adjust(any(), any(), anyInt(), any())).thenThrow(ApiException.conflict("INSUFFICIENT_POINTS", "The customer only has 10 points"));
        mvc.perform(post("/api/admin/loyalty/adjust").header("Authorization", a).contentType(JSON).content(ADJUST_BODY)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_POINTS"));
        doThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_PLATFORM_CONFIG permission")).when(svc).adjust(any(), any(), anyInt(), any());
        mvc.perform(post("/api/admin/loyalty/adjust").header("Authorization", a).contentType(JSON).content(ADJUST_BODY)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
    }

    @Test
    void rewardBodiesAreValidated() throws Exception {
        String a = admin();
        String base = "\"description\":\"A coupon\",\"pointsCost\":750,\"value\":75.00,\"validDays\":30";
        for (String bad : List.of("{}", "{\"name\":\"x\"," + base + "}", "{\"name\":\"" + "n".repeat(81) + "\"," + base + "}", "{\"name\":\"  \"," + base + "}",
                "{\"name\":\"Fine name\",\"description\":\"" + "d".repeat(201) + "\",\"pointsCost\":750,\"value\":75.00,\"validDays\":30}",
                "{\"name\":\"Fine name\",\"description\":\"d\",\"pointsCost\":0,\"value\":75.00,\"validDays\":30}", "{\"name\":\"Fine name\",\"description\":\"d\",\"pointsCost\":1000001,\"value\":75.00,\"validDays\":30}",
                "{\"name\":\"Fine name\",\"description\":\"d\",\"pointsCost\":750,\"value\":0.99,\"validDays\":30}", "{\"name\":\"Fine name\",\"description\":\"d\",\"pointsCost\":750,\"value\":75.005,\"validDays\":30}",
                "{\"name\":\"Fine name\",\"description\":\"d\",\"pointsCost\":750,\"value\":123456789,\"validDays\":30}", "{\"name\":\"Fine name\",\"description\":\"d\",\"pointsCost\":750,\"validDays\":30}",
                "{\"name\":\"Fine name\",\"description\":\"d\",\"pointsCost\":750,\"value\":75.00,\"validDays\":0}", "{\"name\":\"Fine name\",\"description\":\"d\",\"pointsCost\":750,\"value\":75.00,\"validDays\":366}"))
            mvc.perform(post("/api/admin/loyalty/rewards").header("Authorization", a).contentType(JSON).content(bad)).andExpect(status().isBadRequest());
        verify(svc, never()).createReward(any(), any(), any(), anyInt(), any(), anyInt());
    }

    @Test
    void rewardBoundariesAreAccepted() throws Exception {
        when(svc.createReward(any(), any(), any(), anyInt(), any(), anyInt())).thenReturn(new LoyaltyService.Reward(REWARD, "ab", null, 1, "COUPON_FIXED", BigDecimal.ONE, 1, "ACTIVE"));
        String a = admin();
        for (String body : List.of("{\"name\":\"ab\",\"pointsCost\":1,\"value\":1,\"validDays\":1}", "{\"name\":\"" + "n".repeat(80) + "\",\"description\":\"" + "d".repeat(200) + "\",\"pointsCost\":1000000,\"value\":99999999.99,\"validDays\":365}"))
            mvc.perform(post("/api/admin/loyalty/rewards").header("Authorization", a).contentType(JSON).content(body)).andExpect(status().isCreated());
    }

    @Test
    void rewardStatusIsOneOfTwoValuesAndTheIdMustBeAUuid() throws Exception {
        String a = admin();
        when(svc.setRewardStatus(any(), eq(ID), any())).thenReturn(new LoyaltyService.Reward(ID, "n", null, 5, "COUPON_FIXED", BigDecimal.TEN, 30, "INACTIVE"));
        for (String s : List.of("ACTIVE", "INACTIVE")) mvc.perform(put("/api/admin/loyalty/rewards/" + ID + "/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"" + s + "\"}")).andExpect(status().isOk());
        for (String s : List.of("DELETED", "active", "", " ")) mvc.perform(put("/api/admin/loyalty/rewards/" + ID + "/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"" + s + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/loyalty/rewards/" + ID + "/status").header("Authorization", a).contentType(JSON).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/loyalty/rewards/nope/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"ACTIVE\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        when(svc.setRewardStatus(any(), eq(REWARD), any())).thenThrow(ApiException.notFound("REWARD_NOT_FOUND", "Reward not found"));
        mvc.perform(put("/api/admin/loyalty/rewards/" + REWARD + "/status").header("Authorization", a).contentType(JSON).content("{\"status\":\"ACTIVE\"}")).andExpect(status().isNotFound());
    }

    @Test
    void adminReadRoutesAskForTheViewReportsPermissionAndPropagateARefusal() throws Exception {
        String a = admin();
        when(svc.rules()).thenReturn(Map.of("pointsPer100", 5));
        when(svc.rewards(false)).thenReturn(List.of());
        mvc.perform(get("/api/admin/loyalty/rules").header("Authorization", a)).andExpect(status().isOk());
        mvc.perform(get("/api/admin/loyalty/rewards").header("Authorization", a)).andExpect(status().isOk());
        verify(svc, times(2)).require(any(), eq("VIEW_REPORTS"), eq(Map.of()));
        doThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the VIEW_REPORTS permission")).when(svc).require(any(), eq("VIEW_REPORTS"), any());
        mvc.perform(get("/api/admin/loyalty/rules").header("Authorization", a)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
        mvc.perform(get("/api/admin/loyalty/rewards").header("Authorization", a)).andExpect(status().isForbidden());
    }

    @Test
    void adminAccountListsAndLookupsPassTheirParameters() throws Exception {
        String a = bearer("SUPER_ADMIN", "SUPER_ADMIN");
        when(svc.accounts(any(), any(), anyInt(), anyInt())).thenReturn(new LoyaltyService.PageResult<>(List.of(), 0, 15, 0, 0));
        mvc.perform(get("/api/admin/loyalty/accounts").header("Authorization", a)).andExpect(status().isOk());
        verify(svc).accounts(any(), isNull(), eq(0), eq(15));
        mvc.perform(get("/api/admin/loyalty/accounts").param("q", "abc").param("page", "1").param("size", "50").header("Authorization", a)).andExpect(status().isOk());
        verify(svc).accounts(any(), eq("abc"), eq(1), eq(50));
        when(svc.accountForAdmin(any(), eq(ID))).thenReturn(Map.of("account", Map.of("pointsBalance", 3)));
        mvc.perform(get("/api/admin/loyalty/accounts/" + ID).header("Authorization", a)).andExpect(status().isOk()).andExpect(jsonPath("$.account.pointsBalance").value(3));
        mvc.perform(get("/api/admin/loyalty/accounts/not-a-uuid").header("Authorization", a)).andExpect(status().isBadRequest());
        when(svc.stats(any())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_USERS permission"));
        mvc.perform(get("/api/admin/loyalty/stats").header("Authorization", a)).andExpect(status().isForbidden());
    }
}
