package com.shop.order.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.order.OrderApplication;
import com.shop.order.config.Config;
import com.shop.order.domain.Entities.Order;
import com.shop.order.service.OrderService;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Web layer + real security filter chain + real JWT filter + shared exception handler. The service is mocked. */
@WebMvcTest(controllers = OrderController.class)
@Import({Config.class, OrderApplication.class})
class OrderControllerTest {
    private static final String SECRET = "order-service-test-secret-0123456789abcdef";
    private static final String INTERNAL_KEY = "order-test-internal-key";

    @Autowired MockMvc mvc;
    @MockitoBean OrderService service;

    private final JwtService jwt = new JwtService(SECRET, 900);
    private final UUID userId = UUID.randomUUID();

    private String bearer(String type, String... roles) { return "Bearer " + jwt.issue(userId, type, List.of(roles)); }

    // ---------- authentication ----------
    @Test void listingMyOrdersWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/api/customer/orders")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test void expiredTokenIsUnauthorized() throws Exception {
        String expired = new JwtService(SECRET, -60).issue(userId, "CUSTOMER", List.of("CUSTOMER"));
        mvc.perform(get("/api/customer/orders").header("Authorization", "Bearer " + expired)).andExpect(status().isUnauthorized());
    }

    @Test void tokenSignedWithAnotherSecretIsUnauthorized() throws Exception {
        String forged = new JwtService("a-completely-different-secret-0123456789", 900).issue(userId, "CUSTOMER", List.of("CUSTOMER"));
        mvc.perform(get("/api/customer/orders").header("Authorization", "Bearer " + forged)).andExpect(status().isUnauthorized());
    }

    @Test void malformedTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/api/customer/orders").header("Authorization", "Bearer not.a.jwt")).andExpect(status().isUnauthorized());
    }

    // ---------- authorisation by role ----------
    @Test void sellerCannotUseCustomerEndpoints() throws Exception {
        mvc.perform(get("/api/customer/orders").header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
    }

    @Test void customerCannotUseSellerOrAdminEndpoints() throws Exception {
        String t = bearer("CUSTOMER", "CUSTOMER");
        mvc.perform(get("/api/seller/orders").header("Authorization", t)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/orders").header("Authorization", t)).andExpect(status().isForbidden());
    }

    @Test void internalEndpointsRejectJwtAndAcceptOnlyInternalKey() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(get("/api/internal/orders/{id}", id).header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/internal/orders/{id}", id).header("X-Internal-Key", "wrong-key-wrong-key")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test void internalEndpointAcceptsTheSharedKey() throws Exception {
        UUID id = UUID.randomUUID();
        when(service.internalOrder(id)).thenThrow(ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));
        mvc.perform(get("/api/internal/orders/{id}", id).header("X-Internal-Key", INTERNAL_KEY))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
    }

    @Test void adminAndSuperAdminMayListOrders() throws Exception {
        when(service.adminList(any(), any(), any(), anyInt(), anyInt())).thenReturn(new OrderService.PageResult<>(List.of(), 0, 15, 0, 0));
        mvc.perform(get("/api/admin/orders").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk());
        mvc.perform(get("/api/admin/orders").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isOk());
    }

    // ---------- success + pagination + empty ----------
    @Test void myOrdersReturnsAnEmptyPageWithDefaults() throws Exception {
        when(service.myOrders(any(), eq(0), eq(10))).thenReturn(new OrderService.PageResult<Order>(List.of(), 0, 10, 0, 0));
        mvc.perform(get("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.size").value(10));
    }

    @Test void myOrdersForwardsPageAndSize() throws Exception {
        when(service.myOrders(any(), eq(3), eq(25))).thenReturn(new OrderService.PageResult<Order>(List.of(), 3, 25, 0, 0));
        mvc.perform(get("/api/customer/orders?page=3&size=25").header("Authorization", bearer("CUSTOMER", "CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(3));
        verify(service).myOrders(argThatUser(), eq(3), eq(25));
    }

    @Test void nonNumericPageIsBadRequest() throws Exception {
        mvc.perform(get("/api/customer/orders?page=abc").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test void principalPassedToServiceIsTheTokenSubjectNotAnyRequestValue() throws Exception {
        when(service.myOrders(any(), anyInt(), anyInt())).thenReturn(new OrderService.PageResult<Order>(List.of(), 0, 10, 0, 0));
        mvc.perform(get("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isOk());
        verify(service).myOrders(argThatUser(), anyInt(), anyInt());
    }

    private com.shop.common.security.AuthUser argThatUser() { return org.mockito.ArgumentMatchers.argThat(u -> u != null && u.userId().equals(userId) && "CUSTOMER".equals(u.userType())); }

    // ---------- create order validation ----------
    @Test void createOrderRejectsMissingFields() throws Exception {
        mvc.perform(post("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.checkoutId").exists()).andExpect(jsonPath("$.fieldErrors.paymentMethod").exists());
        verifyNoInteractions(service);
    }

    @Test void createOrderRejectsUnknownPaymentMethod() throws Exception {
        mvc.perform(post("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"checkoutId\":\"" + UUID.randomUUID() + "\",\"paymentMethod\":\"BITCOIN\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.paymentMethod").exists());
    }

    @Test void createOrderRejectsInvalidUuid() throws Exception {
        mvc.perform(post("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"checkoutId\":\"not-a-uuid\",\"paymentMethod\":\"COD\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test void createOrderRejectsMalformedJson() throws Exception {
        mvc.perform(post("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content("{oops"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test void createOrderRejectsWrongContentType() throws Exception {
        mvc.perform(post("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test void createOrderReturns201AndCallsServiceWithBodyValues() throws Exception {
        UUID checkout = UUID.randomUUID();
        when(service.create(any(), eq(checkout), eq("COD"))).thenReturn(new OrderService.OrderView(new Order(), List.of(), null, List.of(), List.of(), List.of()));
        mvc.perform(post("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"checkoutId\":\"" + checkout + "\",\"paymentMethod\":\"COD\"}"))
                .andExpect(status().isCreated());
        verify(service).create(argThatUser(), eq(checkout), eq("COD"));
    }

    @Test void businessConflictFromServiceIsMappedTo409WithCode() throws Exception {
        when(service.create(any(), any(), any())).thenThrow(ApiException.conflict("CHECKOUT_EXPIRED", "This checkout has expired"));
        mvc.perform(post("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"checkoutId\":\"" + UUID.randomUUID() + "\",\"paymentMethod\":\"ONLINE\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CHECKOUT_EXPIRED")).andExpect(jsonPath("$.status").value(409));
    }

    @Test void permissionDeniedFromAuthorizationServiceIsForbidden() throws Exception {
        when(service.myOrders(any(), anyInt(), anyInt())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "nope"));
        mvc.perform(get("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
    }

    @Test void unexpectedServiceFailureIsA500WithoutLeakingDetails() throws Exception {
        when(service.myOrders(any(), anyInt(), anyInt())).thenThrow(new IllegalStateException("secret internals"));
        mvc.perform(get("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER")))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("INTERNAL_ERROR")).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret internals"))));
    }

    // ---------- path variable + cancel ----------
    @Test void invalidUuidInPathIsBadRequest() throws Exception {
        mvc.perform(get("/api/customer/orders/{id}", "12345").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test void orderNotFoundIs404() throws Exception {
        UUID id = UUID.randomUUID();
        when(service.myOrder(any(), eq(id))).thenThrow(ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));
        mvc.perform(get("/api/customer/orders/{id}", id).header("Authorization", bearer("CUSTOMER", "CUSTOMER")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
    }

    @Test void cancelRequiresAReasonOfAtLeastThreeCharacters() throws Exception {
        UUID id = UUID.randomUUID();
        String t = bearer("CUSTOMER", "CUSTOMER");
        mvc.perform(post("/api/customer/orders/{id}/cancel", id).header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"ab\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/customer/orders/{id}/cancel", id).header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test void cancelRejectsReasonLongerThan300Characters() throws Exception {
        mvc.perform(post("/api/customer/orders/{id}/cancel", UUID.randomUUID()).header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + "x".repeat(301) + "\"}")).andExpect(status().isBadRequest());
    }

    @Test void cancelAcceptsReasonOfExactlyThreeAndExactly300Characters() throws Exception {
        UUID id = UUID.randomUUID();
        when(service.cancel(any(), eq(id), any())).thenReturn(new OrderService.OrderView(new Order(), List.of(), null, List.of(), List.of(), List.of()));
        String t = bearer("CUSTOMER", "CUSTOMER");
        mvc.perform(post("/api/customer/orders/{id}/cancel", id).header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"abc\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/customer/orders/{id}/cancel", id).header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"" + "x".repeat(300) + "\"}")).andExpect(status().isOk());
    }

    @Test void cancelOfNonCancellableOrderIs409() throws Exception {
        UUID id = UUID.randomUUID();
        when(service.cancel(any(), eq(id), any())).thenThrow(ApiException.conflict("NOT_CANCELLABLE", "An order that is shipped can no longer be cancelled"));
        mvc.perform(post("/api/customer/orders/{id}/cancel", id).header("Authorization", bearer("CUSTOMER", "CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"changed my mind\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_CANCELLABLE"));
    }

    // ---------- seller status transitions ----------
    @Test void sellerStatusOnlyAcceptsProcessingOrPacked() throws Exception {
        String t = bearer("SELLER", "SELLER");
        UUID id = UUID.randomUUID();
        mvc.perform(post("/api/seller/orders/{id}/status", id).header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"DELIVERED\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/seller/orders/{id}/status", id).header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"processing\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test void invalidSellerTransitionFromServiceIs409() throws Exception {
        UUID id = UUID.randomUUID();
        when(service.sellerAdvance(any(), eq(id), eq("PACKED"))).thenThrow(ApiException.conflict("INVALID_TRANSITION", "A pending order can't move to packed"));
        mvc.perform(post("/api/seller/orders/{id}/status", id).header("Authorization", bearer("SELLER", "SELLER")).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PACKED\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
    }

    @Test void sellerStatsAreReturnedAsJsonObject() throws Exception {
        when(service.sellerStats(any())).thenReturn(Map.of("pending", 2L));
        mvc.perform(get("/api/seller/orders/stats").header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isOk()).andExpect(jsonPath("$.pending").value(2));
    }

    // ---------- internal API ----------
    @Test void paymentResultRequiresKnownStatusAndPaymentId() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(post("/api/internal/orders/{id}/payment-result", id).header("X-Internal-Key", INTERNAL_KEY).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"MAYBE\",\"paymentId\":\"p1\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/internal/orders/{id}/payment-result", id).header("X-Internal-Key", INTERNAL_KEY).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SUCCESS\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test void verifiedPurchaseRequiresBothParameters() throws Exception {
        mvc.perform(get("/api/internal/orders/verified-purchase").param("userId", userId.toString()).header("X-Internal-Key", INTERNAL_KEY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_PARAMETER"));
    }

    @Test void verifiedPurchaseReturnsFlag() throws Exception {
        when(service.verifiedPurchase(userId, "p-1")).thenReturn(true);
        mvc.perform(get("/api/internal/orders/verified-purchase").param("userId", userId.toString()).param("productId", "p-1").header("X-Internal-Key", INTERNAL_KEY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.verified").value(true));
    }

    @Test void markReturnedReturns204() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(post("/api/internal/orders/{id}/mark-returned", id).header("X-Internal-Key", INTERNAL_KEY)).andExpect(status().isNoContent());
        verify(service).markReturned(id);
    }

    @Test void unsupportedMethodIs405() throws Exception {
        mvc.perform(delete("/api/customer/orders").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isMethodNotAllowed()).andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }
}
