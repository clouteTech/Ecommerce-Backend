package com.shop.payment.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.payment.PaymentApplication;
import com.shop.payment.config.Config;
import com.shop.payment.service.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = PaymentController.class)
@Import({Config.class, PaymentApplication.class})
class PaymentControllerTest {
    private static final String SECRET = "payment-test-secret-0123456789abcdef-xyz", KEY = "payment-internal-key-1234";
    @Autowired MockMvc mvc;
    @MockitoBean PaymentService svc;
    final JwtService jwt = new JwtService(SECRET, 900);
    final UUID uid = UUID.randomUUID();
    private String bearer(String type) { return "Bearer " + jwt.issue(uid, type, List.of(type)); }
    private PaymentService.Initiated initiated(UUID order) { return new PaymentService.Initiated(UUID.randomUUID(), order, new BigDecimal("99.00"), "INR", "LOCAL_TEST", 1, true, "INITIATED"); }

    @Test void customerEndpointsRequireCustomerRole() throws Exception {
        String body = "{\"orderId\":\"" + UUID.randomUUID() + "\"}";
        mvc.perform(post("/api/customer/payments").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/customer/payments").header("Authorization", bearer("SELLER")).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/customer/payments").header("Authorization", "Bearer " + new JwtService(SECRET, -1).issue(uid, "CUSTOMER", List.of("CUSTOMER"))).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        verifyNoInteractions(svc);
    }
    @Test void adminEndpointsRejectCustomersAndAllowAdmins() throws Exception {
        mvc.perform(get("/api/admin/payments").header("Authorization", bearer("CUSTOMER"))).andExpect(status().isForbidden());
        when(svc.adminList(any(), any(), anyInt(), anyInt())).thenReturn(new PaymentService.PageResult<>(List.of(), 0, 15, 0, 0));
        mvc.perform(get("/api/admin/payments").header("Authorization", bearer("ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/admin/payments").header("Authorization", bearer("SUPER_ADMIN"))).andExpect(status().isOk());
    }
    @Test void internalEndpointsRequireKeyNotJwt() throws Exception {
        String refund = "{\"orderId\":\"" + UUID.randomUUID() + "\",\"amount\":10.00,\"reason\":\"r\"}";
        mvc.perform(post("/api/internal/payments/refund").contentType(MediaType.APPLICATION_JSON).content(refund)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/internal/payments/refund").header("Authorization", bearer("ADMIN")).contentType(MediaType.APPLICATION_JSON).content(refund)).andExpect(status().isForbidden());
        verifyNoInteractions(svc);
    }
    @Test void webhookIsPublicButPassesSignatureHeaderAndRawBodyToService() throws Exception {
        when(svc.webhook(anyString(), any())).thenReturn(Map.of("status", "PROCESSED"));
        mvc.perform(post("/api/payments/webhook").header("X-Signature", "abc").contentType(MediaType.APPLICATION_JSON).content("{\"x\":1}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROCESSED"));
        verify(svc).webhook("{\"x\":1}", "abc");
    }
    @Test void webhookWithoutSignatureHeaderStillReachesServiceWhichRejects() throws Exception {
        when(svc.webhook(anyString(), isNull())).thenThrow(ApiException.unauthorized("BAD_SIGNATURE", "Invalid webhook signature"));
        mvc.perform(post("/api/payments/webhook").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("BAD_SIGNATURE"));
    }
    @Test void initiateReturns201() throws Exception {
        UUID order = UUID.randomUUID(); when(svc.initiate(any(), eq(order))).thenReturn(initiated(order));
        mvc.perform(post("/api/customer/payments").header("Authorization", bearer("CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + order + "\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.amount").value(99.00)).andExpect(jsonPath("$.simulator").value(true));
    }
    @Test void initiateValidatesOrderId() throws Exception {
        String t = bearer("CUSTOMER");
        mvc.perform(post("/api/customer/payments").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.orderId").exists());
        mvc.perform(post("/api/customer/payments").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"zzz\"}")).andExpect(status().isBadRequest());
    }
    @Test void alreadyPaidIs409() throws Exception {
        when(svc.initiate(any(), any())).thenThrow(ApiException.conflict("ALREADY_PAID", "This order has already been paid"));
        mvc.perform(post("/api/customer/payments").header("Authorization", bearer("CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + UUID.randomUUID() + "\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_PAID"));
    }
    @Test void simulateOnlyAcceptsSuccessOrFailure() throws Exception {
        UUID id = UUID.randomUUID(); String t = bearer("CUSTOMER");
        mvc.perform(post("/api/customer/payments/{id}/simulate", id).header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"MAYBE\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/customer/payments/{id}/simulate", "x").header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"SUCCESS\"}")).andExpect(status().isBadRequest());
        when(svc.simulate(any(), eq(id), eq("FAILURE"))).thenReturn(initiated(UUID.randomUUID()));
        mvc.perform(post("/api/customer/payments/{id}/simulate", id).header("Authorization", t).contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"FAILURE\"}")).andExpect(status().isOk());
    }
    @Test void forOrderRequiresOrderIdParameter() throws Exception {
        mvc.perform(get("/api/customer/payments").header("Authorization", bearer("CUSTOMER"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_PARAMETER"));
        when(svc.forOrder(any(), any())).thenReturn(List.of());
        mvc.perform(get("/api/customer/payments").param("orderId", UUID.randomUUID().toString()).header("Authorization", bearer("CUSTOMER"))).andExpect(status().isOk()).andExpect(content().json("[]"));
    }
    @Test void refundAmountBoundariesAreValidated() throws Exception {
        String o = UUID.randomUUID().toString();
        for (String amt : List.of("0", "0.00", "-5", "0.009"))
            mvc.perform(post("/api/internal/payments/refund").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + o + "\",\"amount\":" + amt + ",\"reason\":\"r\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/internal/payments/refund").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + o + "\",\"reason\":\"r\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/internal/payments/refund").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + o + "\",\"amount\":1,\"reason\":\"" + "r".repeat(301) + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/internal/payments/refund").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + o + "\",\"amount\":1,\"reason\":\"r\",\"refundRef\":\"" + "x".repeat(61) + "\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
    }
    @Test void refundAtMinimumAmountIsAcceptedAndReturns201() throws Exception {
        when(svc.refund(any(), any(), any(), any(), any())).thenReturn(new com.shop.payment.domain.Entities.Refund());
        mvc.perform(post("/api/internal/payments/refund").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + UUID.randomUUID() + "\",\"amount\":0.01,\"reason\":\"r\"}")).andExpect(status().isCreated());
        verify(svc).refund(any(), eq(new BigDecimal("0.01")), eq("r"), isNull(), isNull());
    }
    @Test void refundBeyondPaymentIs400() throws Exception {
        when(svc.refund(any(), any(), any(), any(), any())).thenThrow(ApiException.badRequest("REFUND_EXCEEDS_PAYMENT", "too much"));
        mvc.perform(post("/api/internal/payments/refund").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + UUID.randomUUID() + "\",\"amount\":999,\"reason\":\"r\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REFUND_EXCEEDS_PAYMENT"));
    }
    @Test void codCollectedValidatesAndCreates() throws Exception {
        mvc.perform(post("/api/internal/payments/cod-collected").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        when(svc.codCollected(any(), any(), any())).thenReturn(new com.shop.payment.domain.Entities.Payment());
        mvc.perform(post("/api/internal/payments/cod-collected").header("X-Internal-Key", KEY).contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + UUID.randomUUID() + "\",\"userId\":\"" + uid + "\",\"amount\":50}")).andExpect(status().isCreated());
    }
    @Test void adminDetailNotFoundAndInvalidUuid() throws Exception {
        UUID id = UUID.randomUUID(); when(svc.adminDetail(any(), eq(id))).thenThrow(ApiException.notFound("PAYMENT_NOT_FOUND", "Payment not found"));
        mvc.perform(get("/api/admin/payments/{id}", id).header("Authorization", bearer("ADMIN"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/payments/{id}", "1").header("Authorization", bearer("ADMIN"))).andExpect(status().isBadRequest());
    }
}
