package com.shop.cart.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.cart.config.AppProps;
import com.shop.cart.domain.Entities.Cart;
import com.shop.cart.domain.Entities.Checkout;
import com.shop.cart.domain.repo.CartRepository;
import com.shop.cart.domain.repo.CheckoutRepository;
import com.shop.cart.domain.repo.ItemRepository;
import com.shop.common.client.ConfigLookup;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Checkout with delivery validation: plan before reserving, reserve nearest-first, snapshot after reserving, release on failure. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CheckoutDeliveryTest {
    @Mock CartRepository carts; @Mock ItemRepository items; @Mock CheckoutRepository checkouts;
    @Mock InternalClient authz, catalog, inventory, pricing, customer, shipping;
    @Mock StringRedisTemplate redis; @Mock ConfigLookup config;
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final AuthUser u = new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
    final UUID addressId = UUID.randomUUID();
    CartService svc; Cart cart;

    @BeforeEach void setUp() {
        AppProps props = new AppProps("s", 900, "k", "", "", "", "", "", 30, 30, 10, new BigDecimal("999"), new BigDecimal("49"), "");
        svc = spy(new CartService(carts, items, checkouts, authz, catalog, inventory, pricing, customer, props, json, redis, config, new DeliveryCheck(shipping, true, false)));
        cart = new Cart(); cart.setId(UUID.randomUUID());
        doReturn(cart).when(svc).cart(u);
        doReturn(view(line("AERO-15-I5", 1), line("AERO-15-I7", 1))).when(svc).price(cart, true);
        when(customer.get(contains("/addresses/"), eq(Map.class))).thenReturn(Map.of("postalCode", "560001", "city", "Bengaluru", "state", "Karnataka"));
        when(checkouts.findByCartIdAndStatus(any(), any())).thenReturn(Optional.empty());
        when(checkouts.saveAndFlush(any())).thenAnswer(a -> a.getArgument(0));
    }

    static CartService.LineView line(String sku, int q) {
        return new CartService.LineView(UUID.randomUUID().toString(), sku, "p2", "Aero 15", "s1", null, Map.of(), q, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ZERO, null, BigDecimal.ZERO, BigDecimal.TEN, 5, List.of(), "STANDARD");
    }
    static CartService.CartView view(CartService.LineView... l) { return new CartService.CartView(UUID.randomUUID(), List.of(l), BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.TEN, null, null, true, l.length); }

    JsonNode plan(boolean serviceable) throws Exception {
        return json.readTree("{\"estimate\":{\"serviceable\":" + serviceable + ",\"message\":\"Sorry, we do not deliver to 560001 yet.\"},"
                + "\"plan\":[{\"sku\":\"AERO-15-I5\",\"preferredWarehouses\":[\"WH-CHN-01\",\"WH-MUM-01\"]},{\"sku\":\"AERO-15-I7\",\"preferredWarehouses\":[]}]}");
    }

    @Test @SuppressWarnings("unchecked")
    void reservesNearestFirstAndStoresTheDeliverySnapshot() throws Exception {
        when(shipping.post(eq("/api/internal/shipping/delivery-plan"), any(), eq(JsonNode.class))).thenReturn(plan(true));
        when(inventory.post(eq("/api/internal/inventory/reserve"), any(), eq(List.class))).thenReturn(List.of(
                Map.of("sku", "AERO-15-I5", "quantity", 1, "warehouseCode", "WH-CHN-01"), Map.of("sku", "AERO-15-I7", "quantity", 1, "warehouseCode", "WH-DEL-01")));
        when(shipping.post(eq("/api/internal/shipping/delivery-quotes"), any(), eq(JsonNode.class))).thenReturn(json.readTree("{\"estimate\":{\"estimatedDeliveryEnd\":\"2026-12-24\"}}"));

        svc.doCheckout(u, addressId, "key-1");

        ArgumentCaptor<Object> reserve = ArgumentCaptor.forClass(Object.class);
        verify(inventory).post(eq("/api/internal/inventory/reserve"), reserve.capture(), eq(List.class));
        List<Map<String, Object>> lines = (List<Map<String, Object>>) ((Map<String, Object>) reserve.getValue()).get("lines");
        assertEquals(List.of("WH-CHN-01", "WH-MUM-01"), lines.get(0).get("warehouses"));
        assertFalse(lines.get(1).containsKey("warehouses"));                              // no preference: inventory keeps its own rule
        ArgumentCaptor<Object> quote = ArgumentCaptor.forClass(Object.class);
        verify(shipping).post(eq("/api/internal/shipping/delivery-quotes"), quote.capture(), eq(JsonNode.class));
        assertTrue(quote.getValue().toString().contains("WH-DEL-01"));                     // snapshot uses the warehouse actually reserved
        ArgumentCaptor<Checkout> saved = ArgumentCaptor.forClass(Checkout.class);
        verify(checkouts).saveAndFlush(saved.capture());
        assertTrue(saved.getValue().getSnapshot().contains("\"delivery\":{\"estimatedDeliveryEnd\":\"2026-12-24\"}"));
    }

    @Test void nonServiceablePincodeStopsCheckoutBeforeAnyStockIsHeld() throws Exception {
        when(shipping.post(eq("/api/internal/shipping/delivery-plan"), any(), eq(JsonNode.class))).thenReturn(plan(false));
        ApiException e = assertThrows(ApiException.class, () -> svc.doCheckout(u, addressId, "key-2"));
        assertEquals("DELIVERY_NOT_AVAILABLE", e.code()); assertEquals(HttpStatus.CONFLICT, e.status());
        verifyNoInteractions(inventory);
    }

    @Test void reservationIsReleasedWhenDeliveryBecomesImpossibleAfterReserving() throws Exception {
        when(shipping.post(eq("/api/internal/shipping/delivery-plan"), any(), eq(JsonNode.class))).thenReturn(plan(true));
        when(inventory.post(eq("/api/internal/inventory/reserve"), any(), eq(List.class))).thenReturn(List.of(Map.of("sku", "AERO-15-I5", "quantity", 1, "warehouseCode", "WH-CHN-01")));
        when(shipping.post(eq("/api/internal/shipping/delivery-quotes"), any(), eq(JsonNode.class))).thenThrow(ApiException.conflict("DELIVERY_NOT_AVAILABLE", "no"));
        assertThrows(ApiException.class, () -> svc.doCheckout(u, addressId, "key-3"));
        verify(inventory).post(eq("/api/internal/inventory/release"), any(), eq(Object.class));
        verify(checkouts, never()).saveAndFlush(any());
    }

    @Test void reservationTimeoutReleasesTheOrderRef() throws Exception {
        when(shipping.post(eq("/api/internal/shipping/delivery-plan"), any(), eq(JsonNode.class))).thenReturn(plan(true));
        when(inventory.post(eq("/api/internal/inventory/reserve"), any(), eq(List.class)))
            .thenThrow(new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "Inventory service is unavailable"));
        assertThrows(ApiException.class, () -> svc.doCheckout(u, addressId, "key-t"));
        ArgumentCaptor<Object> rel = ArgumentCaptor.forClass(Object.class);
        verify(inventory).post(eq("/api/internal/inventory/release"), rel.capture(), eq(Object.class));
        assertTrue(rel.getValue().toString().contains("ORD-"));
        verify(checkouts, never()).saveAndFlush(any());
    }

    @Test void outOfStockDoesNotCallRelease() throws Exception {
        when(shipping.post(eq("/api/internal/shipping/delivery-plan"), any(), eq(JsonNode.class))).thenReturn(plan(true));
        when(inventory.post(eq("/api/internal/inventory/reserve"), any(), eq(List.class))).thenThrow(ApiException.conflict("INSUFFICIENT_STOCK", "Only 0 left"));
        ApiException e = assertThrows(ApiException.class, () -> svc.doCheckout(u, addressId, "key-s"));
        assertEquals("INSUFFICIENT_STOCK", e.code());
        verify(inventory, never()).post(eq("/api/internal/inventory/release"), any(), eq(Object.class));
    }

    @Test void shippingOutageDoesNotBreakTheExistingCheckout() throws Exception {
        when(shipping.post(anyString(), any(), eq(JsonNode.class))).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "Shipping service is unavailable"));
        when(inventory.post(eq("/api/internal/inventory/reserve"), any(), eq(List.class))).thenReturn(List.of());
        svc.doCheckout(u, addressId, "key-4");
        ArgumentCaptor<Checkout> saved = ArgumentCaptor.forClass(Checkout.class);
        verify(checkouts).saveAndFlush(saved.capture());
        assertFalse(saved.getValue().getSnapshot().contains("\"delivery\""));
    }

    @Test void failClosedRefusesCheckoutWhileShippingIsDown() {
        DeliveryCheck strict = new DeliveryCheck(shipping, true, true);
        when(shipping.post(anyString(), any(), eq(JsonNode.class))).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "down"));
        assertEquals("DELIVERY_CHECK_UNAVAILABLE", assertThrows(ApiException.class, () -> strict.plan("560001", List.of())).code());
    }

    @Test void allocationsNeedTheWarehouseFromInventory() {
        assertEquals(List.of(), CartService.allocations(List.of(Map.of("reservationId", "r1", "quantity", 1)), List.of(line("A-1", 1))));   // older inventory-service response
        assertEquals("WH-MUM-01", CartService.allocations(List.of(Map.of("sku", "a-1", "quantity", 2, "warehouseCode", "WH-MUM-01")), List.of(line("A-1", 2))).get(0).get("warehouseCode"));
    }
}
