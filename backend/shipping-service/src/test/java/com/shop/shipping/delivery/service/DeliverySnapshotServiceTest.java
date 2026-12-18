package com.shop.shipping.delivery.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.*;
import com.shop.shipping.delivery.config.DeliveryProperties;
import com.shop.shipping.delivery.domain.DeliveryEntities.DeliveryEstimate;
import com.shop.shipping.delivery.repo.DeliveryEstimateRepository;
import com.shop.shipping.domain.Entities.Shipment;
import com.shop.shipping.domain.repo.EventRepository;
import com.shop.shipping.domain.repo.ItemRepository;
import com.shop.shipping.domain.repo.ShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliverySnapshotServiceTest {
    @Mock DeliveryEstimationService estimator;
    @Mock DeliveryEstimateRepository estimates;
    @Mock ShipmentRepository shipments;
    @Mock ItemRepository items;
    @Mock EventRepository events;
    @Mock InternalClient orders;
    @Mock InternalClient authz;
    final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
    DeliverySnapshotService svc;
    static final UUID USER = UUID.randomUUID();

    @BeforeEach void setUp() {
        DeliveryProperties p = new DeliveryProperties("Asia/Kolkata", LocalTime.of(14, 0), true, 24, "haversine", new DeliveryProperties.Geocoding("none", "", "", 0, 0, 1000, 7));
        svc = new DeliverySnapshotService(estimator, estimates, shipments, items, events, orders, authz, json, p, Clock.fixed(Instant.parse("2026-12-17T04:30:00Z"), ZoneOffset.UTC));
        when(estimates.saveAndFlush(any())).thenAnswer(a -> { DeliveryEstimate e = a.getArgument(0); if (e.getId() == null) e.setId(UUID.randomUUID()); return e; });
    }

    static LineEstimate line(String sku, String wh, String start, String end) {
        return new LineEstimate(sku, 1, LineStatus.DELIVERABLE, null, wh, "City", "State", new BigDecimal("290.3"), 1, 3, 5, LocalDate.parse("2026-12-18"), LocalDate.parse(start), LocalDate.parse(end));
    }
    static EstimateResponse deliverable(LineEstimate... lines) {
        return new EstimateResponse(true, true, "560001", PincodeStatus.SERVICEABLE, "ok", new Destination("560001", "P", "D", "Karnataka"), "STANDARD", "STRAIGHT_LINE",
                Instant.parse("2026-12-17T04:30:00Z"), List.of(lines), List.of(), lines.length > 1, LocalDate.parse("2026-12-22"), LocalDate.parse("2026-12-28"), true);
    }
    static QuoteRequest quote(String ref) { return new QuoteRequest(ref, USER, "560001", List.of(new AllocatedItem("AERO-15-I5", 1, "WH-CHN-01")), null); }

    @Test void quoteStoresASnapshotForTheReservedWarehouses() {
        when(estimates.findByOrderRef("ORD-1")).thenReturn(Optional.empty());
        when(estimator.estimate(eq("560001"), anyList(), isNull(), any(), isNull())).thenReturn(new DeliveryEstimationService.Result(deliverable(line("AERO-15-I5", "WH-CHN-01", "2026-12-22", "2026-12-24")), List.of()));
        QuoteResponse r = svc.quote(quote("ORD-1"));
        assertTrue(r.stored()); assertEquals("QUOTED", r.status());
        verify(estimator).estimate(eq("560001"), argThat(l -> l.size() == 1 && "WH-CHN-01".equals(l.get(0).fixedWarehouse())), isNull(), any(), isNull());
        verify(estimates).saveAndFlush(argThat(e -> e.getEstimatedDeliveryEnd().equals(LocalDate.parse("2026-12-28")) && e.getSnapshot().contains("WH-CHN-01")));
    }

    @Test void aConfirmedSnapshotIsNeverRecalculated() throws Exception {
        DeliveryEstimate e = new DeliveryEstimate(); e.setId(UUID.randomUUID()); e.setOrderRef("ORD-2"); e.setStatus("CONFIRMED");
        e.setSnapshot(json.writeValueAsString(deliverable(line("A", "W", "2026-12-22", "2026-12-24"))));
        when(estimates.findByOrderRef("ORD-2")).thenReturn(Optional.of(e));
        QuoteResponse r = svc.quote(quote("ORD-2"));
        assertEquals("CONFIRMED", r.status());
        verifyNoInteractions(estimator); verify(estimates, never()).saveAndFlush(any());
    }

    @Test void nonServiceableAtQuoteTimeIsRejected() {
        when(estimates.findByOrderRef("ORD-3")).thenReturn(Optional.empty());
        when(estimator.estimate(any(), anyList(), any(), any(), any())).thenReturn(new DeliveryEstimationService.Result(new EstimateResponse(false, false, "560001", PincodeStatus.NOT_SERVICEABLE,
                "Sorry", null, "STANDARD", null, Instant.now(), List.of(), List.of(), false, null, null, false), List.of()));
        ApiException ex = assertThrows(ApiException.class, () -> svc.quote(quote("ORD-3")));
        assertEquals("DELIVERY_NOT_AVAILABLE", ex.code());
    }

    @Test void undeliverableEstimateIsReturnedButNotStored() {
        when(estimates.findByOrderRef("ORD-4")).thenReturn(Optional.empty());
        LineEstimate pending = new LineEstimate("A", 1, LineStatus.LOCATION_UNAVAILABLE, "x", null, null, null, null, null, null, null, null, null, null);
        when(estimator.estimate(any(), anyList(), any(), any(), any())).thenReturn(new DeliveryEstimationService.Result(new EstimateResponse(true, false, "560001", PincodeStatus.SERVICEABLE,
                "Some items", null, "STANDARD", null, Instant.now(), List.of(pending), List.of(), false, null, null, true), List.of()));
        QuoteResponse r = svc.quote(quote("ORD-4"));
        assertFalse(r.stored()); verify(estimates, never()).saveAndFlush(any());
    }

    @Test void confirmBindsTheOrderAndIsIdempotent() {
        DeliveryEstimate e = new DeliveryEstimate(); e.setOrderRef("ORD-5"); e.setStatus("QUOTED");
        when(estimates.findByOrderRef("ORD-5")).thenReturn(Optional.of(e));
        UUID orderId = UUID.randomUUID();
        svc.confirm("ORD-5", orderId); svc.confirm("ORD-5", orderId);
        assertEquals("CONFIRMED", e.getStatus()); assertEquals(orderId, e.getOrderId());
        verify(estimates, times(1)).save(e);
    }

    @Test void shipmentGetsTheWindowPromisedForItsOwnSkus() throws Exception {
        DeliveryEstimate e = new DeliveryEstimate(); e.setId(UUID.randomUUID()); e.setOrderRef("ORD-6"); e.setStatus("CONFIRMED");
        e.setEstimatedDeliveryStart(LocalDate.parse("2026-12-22")); e.setEstimatedDeliveryEnd(LocalDate.parse("2026-12-28"));
        e.setSnapshot(json.writeValueAsString(deliverable(line("AERO-15-I5", "WH-CHN-01", "2026-12-22", "2026-12-24"), line("AERO-15-I7", "WH-MUM-01", "2026-12-24", "2026-12-28"))));
        when(estimates.findByOrderRef("ORD-6")).thenReturn(Optional.of(e));
        Shipment s = new Shipment(); s.setOrderNumber("ORD-6");
        assertTrue(svc.applyToShipment(s, List.of("aero-15-i5")));
        assertEquals(e.getId(), s.getDeliveryEstimateId());
        assertEquals(LocalDate.parse("2026-12-22"), s.getEstimatedDeliveryStart()); assertEquals(LocalDate.parse("2026-12-24"), s.getEstimatedDelivery());
    }

    @Test void ordersWithoutASnapshotKeepTheOldShipmentRule() {
        when(estimates.findByOrderRef("OLD-1")).thenReturn(Optional.empty());
        Shipment s = new Shipment(); s.setOrderNumber("OLD-1"); s.setEstimatedDelivery(LocalDate.parse("2026-12-20"));
        assertFalse(svc.applyToShipment(s, List.of("X")));
        assertEquals(LocalDate.parse("2026-12-20"), s.getEstimatedDelivery());
    }

    @Test void customersCannotSeeOtherCustomersOrders() {
        UUID orderId = UUID.randomUUID();
        var node = json.createObjectNode(); node.putObject("order").put("userId", UUID.randomUUID().toString()).put("orderNumber", "ORD-7");
        when(orders.get(eq("/api/internal/orders/" + orderId), any())).thenReturn(node);
        ApiException ex = assertThrows(ApiException.class, () -> svc.details(new AuthUser(USER, "CUSTOMER", List.of("CUSTOMER")), orderId));
        assertEquals("ORDER_NOT_FOUND", ex.code());
    }
}
