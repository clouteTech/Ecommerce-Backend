package com.shop.order.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.ConfigLookup;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.order.config.AppProps;
import com.shop.order.domain.Entities.*;
import com.shop.order.domain.repo.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderServiceTest {
    @Mock OrderRepository orders; @Mock ItemRepository items; @Mock AddressRepository addresses; @Mock FulfilmentRepository fulfilments; @Mock FulfilmentItemRepository fItems; @Mock HistoryRepository history;
    @Mock InternalClient authz, cart, inventory, pricing, payment, seller; @Mock JdbcTemplate jdbc; @Mock TransactionTemplate tx; @Mock ConfigLookup config;
    OrderService svc;
    final AuthUser customer = new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
    final AuthUser sellerUser = new AuthUser(UUID.randomUUID(), "SELLER", List.of("SELLER"));

    @SuppressWarnings("unchecked")
    @BeforeEach void setUp() {
        AppProps props = new AppProps("s", 900, "k", "a", "c", "i", "p", "pay", "sel", new BigDecimal("18"), 35);
        svc = new OrderService(orders, items, addresses, fulfilments, fItems, history, authz, cart, inventory, pricing, payment, seller, props, new ObjectMapper(), jdbc, tx, config);
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<?>) i.getArgument(0)).doInTransaction(null));
        doAnswer(i -> { ((Consumer<TransactionStatus>) i.getArgument(0)).accept(null); return null; }).when(tx).executeWithoutResult(any());
        allow(true);
        when(addresses.findByOrderId(any())).thenReturn(Optional.empty());
        when(items.findByOrderIdOrderBySkuAsc(any())).thenReturn(List.of());
        when(fulfilments.findByOrderId(any())).thenReturn(List.of());
        when(fItems.findByFulfilmentIdIn(any())).thenReturn(List.of());
        when(history.findByOrderIdOrderByCreatedAtAsc(any())).thenReturn(List.of());
    }

    private void allow(boolean allowed) { when(authz.post(eq("/api/internal/authz/check"), any(), eq(OrderService.Decision.class))).thenReturn(new OrderService.Decision(allowed, "r", "p")); }
    private Order order(String status, String payStatus) { Order o = new Order(); o.setId(UUID.randomUUID()); o.setOrderNumber("ORD-1"); o.setUserId(customer.userId()); o.setStatus(status); o.setPaymentStatus(payStatus); o.setTotal(new BigDecimal("118.00")); o.setPaymentMethod("ONLINE"); return o; }
    private Fulfilment fulfilment(UUID orderId, String status, String sellerId) { Fulfilment f = new Fulfilment(); f.setId(UUID.randomUUID()); f.setOrderId(orderId); f.setStatus(status); f.setSellerId(sellerId); return f; }
    private void sellerIs(UUID sid) { when(seller.get(startsWith("/api/internal/seller/by-user/"), eq(OrderService.SellerRef.class))).thenReturn(new OrderService.SellerRef(sid)); }

    // ---------- derive ----------
    @Test void deriveIsCancelledWhenAllFulfilmentsAreCancelledOrEmpty() {
        assertThat(OrderService.derive(List.of())).isEqualTo("CANCELLED");
        assertThat(OrderService.derive(List.of(fulfilment(null, "CANCELLED", "s")))).isEqualTo("CANCELLED");
    }
    @Test void deriveIsConfirmedWhileEverythingIsPending() { assertThat(OrderService.derive(List.of(fulfilment(null, "PENDING", "a"), fulfilment(null, "PENDING", "b")))).isEqualTo("CONFIRMED"); }
    @Test void deriveIsProcessingWhenAnyFulfilmentHasStarted() { assertThat(OrderService.derive(List.of(fulfilment(null, "PENDING", "a"), fulfilment(null, "PACKED", "b")))).isEqualTo("PROCESSING"); }
    @Test void deriveIsShippedOnlyWhenAllLiveAreShippedOrDelivered() {
        assertThat(OrderService.derive(List.of(fulfilment(null, "SHIPPED", "a"), fulfilment(null, "DELIVERED", "b")))).isEqualTo("SHIPPED");
        assertThat(OrderService.derive(List.of(fulfilment(null, "SHIPPED", "a"), fulfilment(null, "PACKED", "b")))).isEqualTo("PROCESSING");
    }
    @Test void deriveIgnoresCancelledFulfilmentsAndIsDeliveredWhenAllLiveDelivered() {
        assertThat(OrderService.derive(List.of(fulfilment(null, "DELIVERED", "a"), fulfilment(null, "CANCELLED", "b")))).isEqualTo("DELIVERED");
    }

    // ---------- tax breakdown / money ----------
    private Item taxed(String cls, String rate, String line, String tax) { Item i = new Item(); i.setId(UUID.randomUUID()); i.setTaxClass(cls); i.setTaxRate(new BigDecimal(rate)); i.setLineTotal(new BigDecimal(line)); i.setTaxAmount(new BigDecimal(tax)); return i; }
    @Test void taxBreakdownGroupsLinesBySameClassAndRate() {
        List<OrderService.TaxPart> parts = OrderService.taxBreakdown(List.of(taxed("STANDARD", "18", "118.00", "18.00"), taxed("STANDARD", "18", "59.00", "9.00"), taxed("REDUCED", "5", "105.00", "5.00")));
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).taxableIncludingTax()).isEqualByComparingTo("177.00");
        assertThat(parts.get(0).tax()).isEqualByComparingTo("27.00");
        assertThat(parts.get(1).taxClass()).isEqualTo("REDUCED");
    }
    @Test void taxBreakdownOfNoItemsIsEmpty() { assertThat(OrderService.taxBreakdown(List.of())).isEmpty(); }
    @Test void moneyRoundsHalfUpToTwoDecimals() {
        assertThat(OrderService.money(new BigDecimal("1.005"))).isEqualByComparingTo("1.01");
        assertThat(OrderService.money(new BigDecimal("1.004")).scale()).isEqualTo(2);
    }

    // ---------- authorization ----------
    @Test void requireThrowsForbiddenWhenAuthorizationServiceDenies() {
        allow(false);
        assertThatThrownBy(() -> svc.myOrders(customer, 0, 10)).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(403); assertThat(e.code()).isEqualTo("PERMISSION_DENIED"); });
        verifyNoInteractions(orders);
    }
    @Test void requireFailsClosedWhenAuthorizationServiceReturnsNothing() {
        when(authz.post(anyString(), any(), eq(OrderService.Decision.class))).thenReturn(null);
        assertThatThrownBy(() -> svc.myOrder(customer, UUID.randomUUID())).isInstanceOf(ApiException.class);
    }
    @Test void requirePropagatesDownstreamOutage() {
        when(authz.post(anyString(), any(), eq(OrderService.Decision.class))).thenThrow(new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "down"));
        assertThatThrownBy(() -> svc.adminList(customer, null, null, 0, 10)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("DOWNSTREAM_UNAVAILABLE"));
    }

    // ---------- paging boundaries ----------
    @Test void myOrdersClampsNegativePageAndOversizedSize() {
        when(orders.findByUserIdOrderByCreatedAtDesc(any(), any())).thenReturn(new PageImpl<>(List.of()));
        svc.myOrders(customer, -5, 1000);
        ArgumentCaptor<Pageable> pc = ArgumentCaptor.forClass(Pageable.class);
        verify(orders).findByUserIdOrderByCreatedAtDesc(eq(customer.userId()), pc.capture());
        assertThat(pc.getValue().getPageNumber()).isZero();
        assertThat(pc.getValue().getPageSize()).isEqualTo(50);
    }
    @Test void myOrdersClampsZeroSizeToOne() {
        when(orders.findByUserIdOrderByCreatedAtDesc(any(), any())).thenReturn(new PageImpl<>(List.of()));
        svc.myOrders(customer, 0, 0);
        ArgumentCaptor<Pageable> pc = ArgumentCaptor.forClass(Pageable.class);
        verify(orders).findByUserIdOrderByCreatedAtDesc(any(), pc.capture());
        assertThat(pc.getValue().getPageSize()).isEqualTo(1);
    }
    @Test void myOrdersMapsPageMetadata() {
        Order o = order("CONFIRMED", "PAID");
        when(orders.findByUserIdOrderByCreatedAtDesc(any(), any())).thenReturn(new PageImpl<>(List.of(o), PageRequest.of(1, 10), 11));
        var r = svc.myOrders(customer, 1, 10);
        assertThat(r.items()).containsExactly(o); assertThat(r.page()).isEqualTo(1); assertThat(r.total()).isEqualTo(11); assertThat(r.totalPages()).isEqualTo(2);
    }
    @Test void adminListCapsSizeAt100AndTreatsNullFiltersAsEmpty() {
        when(orders.search(any(), any(), any())).thenReturn(new PageImpl<>(List.of()));
        svc.adminList(customer, null, "  ab ", 0, 9999);
        ArgumentCaptor<Pageable> pc = ArgumentCaptor.forClass(Pageable.class);
        verify(orders).search(eq(""), eq("ab"), pc.capture());
        assertThat(pc.getValue().getPageSize()).isEqualTo(100);
        assertThat(pc.getValue().getSort().getOrderFor("createdAt").isDescending()).isTrue();
    }

    // ---------- lookups ----------
    @Test void myOrderOfAnotherUserIsNotFound() {
        UUID id = UUID.randomUUID();
        when(orders.findByIdAndUserId(id, customer.userId())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> svc.myOrder(customer, id)).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(404); assertThat(e.code()).isEqualTo("ORDER_NOT_FOUND"); });
    }
    @Test void internalOrderNotFound() { assertThatThrownBy(() -> svc.internalOrder(UUID.randomUUID())).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status().value()).isEqualTo(404)); }
    @Test void myOrderReturnsViewWithTaxBreakdown() {
        Order o = order("CONFIRMED", "PAID"); when(orders.findByIdAndUserId(o.getId(), customer.userId())).thenReturn(Optional.of(o));
        Item i = taxed("STANDARD", "18", "118.00", "18.00"); i.setSku("S1"); when(items.findByOrderIdOrderBySkuAsc(o.getId())).thenReturn(List.of(i));
        var v = svc.myOrder(customer, o.getId());
        assertThat(v.order()).isSameAs(o); assertThat(v.taxBreakdown()).hasSize(1);
    }

    // ---------- cancel ----------
    @Test void cancelRejectsOrdersThatAreNotPendingOrConfirmed() {
        for (String st : List.of("SHIPPED", "DELIVERED", "CANCELLED", "PROCESSING", "RETURNED")) {
            Order o = order(st, "PAID"); when(orders.findByIdAndUserId(o.getId(), customer.userId())).thenReturn(Optional.of(o));
            assertThatThrownBy(() -> svc.cancel(customer, o.getId(), "reason")).as(st).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(409); assertThat(e.code()).isEqualTo("NOT_CANCELLABLE"); });
        }
        verify(orders, never()).save(any());
    }
    @Test void cancelRejectedOnceSellerStartedProcessing() {
        Order o = order("CONFIRMED", "PAID"); when(orders.findByIdAndUserId(o.getId(), customer.userId())).thenReturn(Optional.of(o));
        when(fulfilments.findByOrderId(o.getId())).thenReturn(List.of(fulfilment(o.getId(), "PROCESSING", "s")));
        assertThatThrownBy(() -> svc.cancel(customer, o.getId(), "reason")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("NOT_CANCELLABLE"));
        verifyNoInteractions(payment, inventory);
    }
    @Test void cancelPaidOrderRefundsReleasesStockAndReversesCoupon() {
        Order o = order("CONFIRMED", "PAID"); o.setCouponCode("SAVE10");
        when(orders.findByIdAndUserId(o.getId(), customer.userId())).thenReturn(Optional.of(o));
        when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        Fulfilment f = fulfilment(o.getId(), "PENDING", "s"); when(fulfilments.findByOrderId(o.getId())).thenReturn(List.of(f));
        svc.cancel(customer, o.getId(), "changed my mind");
        assertThat(o.getStatus()).isEqualTo("CANCELLED"); assertThat(o.getPaymentStatus()).isEqualTo("REFUNDED"); assertThat(o.getCancelReason()).isEqualTo("changed my mind");
        assertThat(f.getStatus()).isEqualTo("CANCELLED");
        verify(inventory).post(eq("/api/internal/inventory/release"), eq(Map.of("orderRef", "ORD-1")), any());
        verify(pricing).post(eq("/api/internal/pricing/reverse"), any(), any());
        verify(payment).post(eq("/api/internal/payments/refund"), any(), any());
        verify(jdbc).update(contains("outbox_events"), eq(o.getId()), eq("OrderCancelled"), anyString());
    }
    @Test void cancelUnpaidOrderDoesNotRefundOrReverseWithoutCoupon() {
        Order o = order("PENDING_PAYMENT", "PENDING");
        when(orders.findByIdAndUserId(o.getId(), customer.userId())).thenReturn(Optional.of(o)); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        svc.cancel(customer, o.getId(), "no longer needed");
        assertThat(o.getStatus()).isEqualTo("CANCELLED"); assertThat(o.getPaymentStatus()).isEqualTo("PENDING");
        verifyNoInteractions(payment, pricing);
    }
    @Test void cancelStillSucceedsWhenDownstreamCleanupFails() {
        Order o = order("CONFIRMED", "PAID");
        when(orders.findByIdAndUserId(o.getId(), customer.userId())).thenReturn(Optional.of(o)); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        when(inventory.post(anyString(), any(), any())).thenThrow(new RuntimeException("down")); when(payment.post(anyString(), any(), any())).thenThrow(new RuntimeException("down"));
        assertThatCode(() -> svc.cancel(customer, o.getId(), "reason")).doesNotThrowAnyException();
        assertThat(o.getStatus()).isEqualTo("CANCELLED");
    }
    @Test void cancelUnpaidSchedulerSkipsOrdersThatCannotBeCancelledAndContinues() {
        Order started = order("SHIPPED", "PAID"), stale = order("PENDING_PAYMENT", "PENDING");
        when(orders.findByStatusAndCreatedAtBefore(eq("PENDING_PAYMENT"), any(Instant.class))).thenReturn(List.of(started, stale));
        when(orders.findById(stale.getId())).thenReturn(Optional.of(stale));
        svc.cancelUnpaid();
        assertThat(started.getStatus()).isEqualTo("SHIPPED"); assertThat(stale.getStatus()).isEqualTo("CANCELLED");
        assertThat(stale.getCancelReason()).contains("not completed in time");
    }
    @Test void cancelUnpaidSchedulerUsesConfiguredTimeoutAsCutoff() {
        when(orders.findByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of());
        Instant before = Instant.now();
        svc.cancelUnpaid();
        ArgumentCaptor<Instant> c = ArgumentCaptor.forClass(Instant.class);
        verify(orders).findByStatusAndCreatedAtBefore(eq("PENDING_PAYMENT"), c.capture());
        assertThat(c.getValue()).isBetween(before.minusSeconds(35 * 60 + 5), Instant.now().minusSeconds(35 * 60 - 5));
    }

    // ---------- payment result ----------
    @Test void paymentResultForUnknownOrderIsNotFound() { assertThatThrownBy(() -> svc.paymentResult(UUID.randomUUID(), "SUCCESS", "p")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status().value()).isEqualTo(404)); }
    @Test void paymentSuccessConfirmsOrderAndConfirmsStock() {
        Order o = order("PENDING_PAYMENT", "PENDING"); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        svc.paymentResult(o.getId(), "SUCCESS", "pay-1");
        assertThat(o.getStatus()).isEqualTo("CONFIRMED"); assertThat(o.getPaymentStatus()).isEqualTo("PAID");
        verify(inventory).post(eq("/api/internal/inventory/confirm"), eq(Map.of("orderRef", "ORD-1")), any());
        ArgumentCaptor<History> h = ArgumentCaptor.forClass(History.class); verify(history).save(h.capture());
        assertThat(h.getValue().getFromStatus()).isEqualTo("PENDING_PAYMENT"); assertThat(h.getValue().getToStatus()).isEqualTo("CONFIRMED"); assertThat(h.getValue().getReason()).contains("pay-1");
    }
    @Test void paymentSuccessReplayIsIdempotent() {
        Order o = order("CONFIRMED", "PAID"); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        svc.paymentResult(o.getId(), "SUCCESS", "pay-1");
        verifyNoInteractions(inventory, payment); verify(orders, never()).save(any()); verify(history, never()).save(any());
    }
    @Test void paymentSuccessForCancelledOrderRefundsTheLatePayment() {
        Order o = order("CANCELLED", "PENDING"); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        svc.paymentResult(o.getId(), "SUCCESS", "pay-1");
        assertThat(o.getStatus()).isEqualTo("CANCELLED"); assertThat(o.getPaymentStatus()).isEqualTo("PAID");
        verify(payment).post(eq("/api/internal/payments/refund"), any(), any()); verify(inventory, never()).post(anyString(), any(), any());
    }
    @Test void paymentFailedMarksOnlyPendingPaymentOrders() {
        Order o = order("PENDING_PAYMENT", "PENDING"); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        svc.paymentResult(o.getId(), "FAILED", "pay-1");
        assertThat(o.getPaymentStatus()).isEqualTo("FAILED"); assertThat(o.getStatus()).isEqualTo("PENDING_PAYMENT");
        Order done = order("CONFIRMED", "PAID"); when(orders.findById(done.getId())).thenReturn(Optional.of(done));
        svc.paymentResult(done.getId(), "FAILED", "pay-2");
        assertThat(done.getPaymentStatus()).isEqualTo("PAID");
    }
    @Test void paymentRetryResetsOnlyFailedPendingPaymentOrders() {
        Order o = order("PENDING_PAYMENT", "FAILED"); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        svc.paymentRetrying(o.getId()); assertThat(o.getPaymentStatus()).isEqualTo("PENDING");
        Order paid = order("CONFIRMED", "PAID"); when(orders.findById(paid.getId())).thenReturn(Optional.of(paid));
        svc.paymentRetrying(paid.getId()); assertThat(paid.getPaymentStatus()).isEqualTo("PAID");
        assertThatCode(() -> svc.paymentRetrying(UUID.randomUUID())).doesNotThrowAnyException();
    }

    // ---------- seller transitions ----------
    private Fulfilment sellerSetup(String fStatus, String oStatus) {
        UUID sid = UUID.randomUUID(); sellerIs(sid);
        Order o = order(oStatus, "PAID"); Fulfilment f = fulfilment(o.getId(), fStatus, sid.toString());
        when(fulfilments.findById(f.getId())).thenReturn(Optional.of(f)); when(orders.findById(o.getId())).thenReturn(Optional.of(o)); when(fulfilments.findByOrderId(o.getId())).thenReturn(List.of(f));
        return f;
    }
    @Test void sellerMayMovePendingToProcessingThenPacked() {
        Fulfilment f = sellerSetup("PENDING", "CONFIRMED");
        svc.sellerAdvance(sellerUser, f.getId(), "PROCESSING"); assertThat(f.getStatus()).isEqualTo("PROCESSING");
        svc.sellerAdvance(sellerUser, f.getId(), "PACKED"); assertThat(f.getStatus()).isEqualTo("PACKED");
    }
    @Test void sellerCannotSkipAStep() {
        Fulfilment f = sellerSetup("PENDING", "CONFIRMED");
        assertThatThrownBy(() -> svc.sellerAdvance(sellerUser, f.getId(), "PACKED")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_TRANSITION"));
        assertThat(f.getStatus()).isEqualTo("PENDING");
    }
    @Test void sellerCannotMoveBackwardsOrRepeat() {
        Fulfilment f = sellerSetup("PACKED", "PROCESSING");
        assertThatThrownBy(() -> svc.sellerAdvance(sellerUser, f.getId(), "PROCESSING")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_TRANSITION"));
        assertThatThrownBy(() -> svc.sellerAdvance(sellerUser, f.getId(), "PACKED")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_TRANSITION"));
    }
    @Test void sellerCannotShipOrDeliverDirectly() {
        Fulfilment f = sellerSetup("PACKED", "PROCESSING");
        assertThatThrownBy(() -> svc.sellerAdvance(sellerUser, f.getId(), "SHIPPED")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_TRANSITION"));
    }
    @Test void sellerCannotAdvanceUnpaidOrCancelledOrDeliveredOrders() {
        for (String st : List.of("PENDING_PAYMENT", "CANCELLED", "DELIVERED")) {
            Fulfilment f = sellerSetup("PENDING", st);
            assertThatThrownBy(() -> svc.sellerAdvance(sellerUser, f.getId(), "PROCESSING")).as(st).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ORDER_NOT_ACTIVE"));
        }
    }
    @Test void sellerCannotTouchAnotherSellersFulfilment() {
        sellerIs(UUID.randomUUID());
        Fulfilment f = fulfilment(UUID.randomUUID(), "PENDING", UUID.randomUUID().toString()); when(fulfilments.findById(f.getId())).thenReturn(Optional.of(f));
        assertThatThrownBy(() -> svc.sellerAdvance(sellerUser, f.getId(), "PROCESSING")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        assertThatThrownBy(() -> svc.sellerOrder(sellerUser, f.getId())).isInstanceOf(ApiException.class);
    }
    @Test void sellerNeedsManageOrdersPermission() {
        allow(false);
        assertThatThrownBy(() -> svc.sellerStats(sellerUser)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PERMISSION_DENIED"));
        verifyNoInteractions(seller, fulfilments);
    }
    @Test void sellerStatsListsEveryStatusInOrder() {
        sellerIs(UUID.randomUUID()); when(fulfilments.countBySellerIdAndStatus(any(), eq("PENDING"))).thenReturn(4L);
        Map<String, Long> m = svc.sellerStats(sellerUser);
        assertThat(m.keySet()).containsExactly("pending", "processing", "packed", "shipped", "delivered", "cancelled"); assertThat(m.get("pending")).isEqualTo(4L); assertThat(m.get("delivered")).isZero();
    }
    @Test void sellerOrdersHidesUnpaidOrdersAndFiltersByStatus() {
        sellerIs(UUID.randomUUID());
        Order paid = order("CONFIRMED", "PAID"), unpaid = order("PENDING_PAYMENT", "PENDING");
        Fulfilment f1 = fulfilment(paid.getId(), "PENDING", "x"), f2 = fulfilment(unpaid.getId(), "PENDING", "x");
        when(fulfilments.findBySellerIdAndStatusOrderByCreatedAtDesc(any(), eq("PENDING"), any())).thenReturn(new PageImpl<>(List.of(f1, f2)));
        when(orders.findById(paid.getId())).thenReturn(Optional.of(paid)); when(orders.findById(unpaid.getId())).thenReturn(Optional.of(unpaid));
        var r = svc.sellerOrders(sellerUser, "PENDING", 0, 10);
        assertThat(r.items()).hasSize(1); assertThat(r.items().get(0).orderStatus()).isEqualTo("CONFIRMED");
        verify(fulfilments, never()).findBySellerIdOrderByCreatedAtDesc(any(), any());
    }
    @Test void sellerOrdersWithBlankStatusUsesUnfilteredQuery() {
        sellerIs(UUID.randomUUID()); when(fulfilments.findBySellerIdOrderByCreatedAtDesc(any(), any())).thenReturn(new PageImpl<>(List.of()));
        assertThat(svc.sellerOrders(sellerUser, "  ", 0, 10).items()).isEmpty();
    }

    // ---------- shipping callbacks ----------
    @Test void internalFulfilmentReplayOfEarlierStatusChangesNothing() {
        Order o = order("SHIPPED", "PAID"); Fulfilment f = fulfilment(o.getId(), "SHIPPED", "s");
        when(fulfilments.findById(f.getId())).thenReturn(Optional.of(f)); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        svc.internalFulfilment(f.getId(), "SHIPPED");
        verifyNoInteractions(inventory); verify(fulfilments, never()).save(any());
    }
    @Test void internalFulfilmentShippedCommitsStockAndUpdatesOrder() {
        Order o = order("PROCESSING", "PAID"); Fulfilment f = fulfilment(o.getId(), "PACKED", "s");
        when(fulfilments.findById(f.getId())).thenReturn(Optional.of(f)); when(orders.findById(o.getId())).thenReturn(Optional.of(o)); when(fulfilments.findByOrderId(o.getId())).thenReturn(List.of(f));
        svc.internalFulfilment(f.getId(), "SHIPPED");
        assertThat(f.getStatus()).isEqualTo("SHIPPED"); assertThat(o.getStatus()).isEqualTo("SHIPPED");
        verify(inventory).post(eq("/api/internal/inventory/commit"), any(), any());
    }
    @Test void internalFulfilmentRejectsTargetsOtherThanShippedOrDelivered() {
        Order o = order("CONFIRMED", "PAID"); Fulfilment f = fulfilment(o.getId(), "PENDING", "s");
        when(fulfilments.findById(f.getId())).thenReturn(Optional.of(f)); when(orders.findById(o.getId())).thenReturn(Optional.of(o));
        assertThatThrownBy(() -> svc.internalFulfilment(f.getId(), "PACKED")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_TARGET"));
    }
    @Test void internalFulfilmentUnknownIsNotFound() { assertThatThrownBy(() -> svc.internalFulfilment(UUID.randomUUID(), "SHIPPED")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status().value()).isEqualTo(404)); }
    @Test void codOrderIsMarkedPaidAndPaymentRecordedWhenDelivered() {
        Order o = order("SHIPPED", "COD_DUE"); o.setPaymentMethod("COD"); Fulfilment f = fulfilment(o.getId(), "SHIPPED", "s");
        when(fulfilments.findById(f.getId())).thenReturn(Optional.of(f)); when(orders.findById(o.getId())).thenReturn(Optional.of(o)); when(fulfilments.findByOrderId(o.getId())).thenReturn(List.of(f));
        svc.internalFulfilment(f.getId(), "DELIVERED");
        assertThat(o.getStatus()).isEqualTo("DELIVERED"); assertThat(o.getPaymentStatus()).isEqualTo("PAID");
        verify(payment).post(eq("/api/internal/payments/cod-collected"), any(), any());
    }
    @Test void codPaymentFailureLeavesOrderCodDue() {
        Order o = order("DELIVERED", "COD_DUE"); o.setPaymentMethod("COD");
        when(orders.findById(o.getId())).thenReturn(Optional.of(o)); when(payment.post(anyString(), any(), any())).thenThrow(new RuntimeException("down"));
        svc.collectCod(o.getId());
        assertThat(o.getPaymentStatus()).isEqualTo("COD_DUE");
    }
    @Test void collectCodIgnoresOnlineOrdersAndNotYetDelivered() {
        Order online = order("DELIVERED", "PAID"); when(orders.findById(online.getId())).thenReturn(Optional.of(online)); svc.collectCod(online.getId());
        Order cod = order("SHIPPED", "COD_DUE"); cod.setPaymentMethod("COD"); when(orders.findById(cod.getId())).thenReturn(Optional.of(cod)); svc.collectCod(cod.getId());
        verifyNoInteractions(payment);
    }

    // ---------- returns ----------
    @Test void markReturnedOnlyAffectsDeliveredOrders() {
        Order d = order("DELIVERED", "PAID"); when(orders.findById(d.getId())).thenReturn(Optional.of(d)); svc.markReturned(d.getId());
        assertThat(d.getStatus()).isEqualTo("RETURNED"); assertThat(d.getPaymentStatus()).isEqualTo("REFUNDED");
        Order s = order("SHIPPED", "PAID"); when(orders.findById(s.getId())).thenReturn(Optional.of(s)); svc.markReturned(s.getId());
        assertThat(s.getStatus()).isEqualTo("SHIPPED");
        assertThatThrownBy(() -> svc.markReturned(UUID.randomUUID())).isInstanceOf(ApiException.class);
    }

    // ---------- analytics + verified purchase ----------
    @Test void verifiedPurchaseIsTrueOnlyForDeliveredItems() {
        UUID u = UUID.randomUUID(); when(items.deliveredCount(u, "p1")).thenReturn(1L); when(items.deliveredCount(u, "p2")).thenReturn(0L);
        assertThat(svc.verifiedPurchase(u, "p1")).isTrue(); assertThat(svc.verifiedPurchase(u, "p2")).isFalse();
    }
    @Test void analyticsBuildsStatusCountsRevenueAndDailySeries() {
        when(orders.countByStatus("CONFIRMED")).thenReturn(3L); when(orders.revenue()).thenReturn(new BigDecimal("10.5")); when(orders.count()).thenReturn(7L);
        when(orders.daily(any())).thenReturn(List.<Object[]>of(new Object[]{"2026-01-01", 2L, new BigDecimal("5")}));
        Map<String, Object> m = svc.analytics(customer);
        @SuppressWarnings("unchecked") Map<String, Long> by = (Map<String, Long>) m.get("byStatus");
        assertThat(by.get("confirmed")).isEqualTo(3L); assertThat(by).hasSize(7); assertThat((BigDecimal) m.get("revenue")).isEqualByComparingTo("10.50"); assertThat(m.get("orders")).isEqualTo(7L);
        @SuppressWarnings("unchecked") List<Map<String, Object>> daily = (List<Map<String, Object>>) m.get("daily");
        assertThat(daily).singleElement().satisfies(d -> { assertThat(d.get("date")).isEqualTo("2026-01-01"); assertThat(d.get("orders")).isEqualTo(2L); });
    }
    @Test void deliveredItemsOnlyIncludesItemsLinkedToTheDeliveredFulfilment() {
        Order o = order("DELIVERED", "PAID"); Fulfilment f = fulfilment(o.getId(), "DELIVERED", "s"); f.setUpdatedAt(Instant.now());
        Item mine = taxed("STANDARD", "18", "100.00", "15.25"); mine.setSku("A"); mine.setQuantity(2); Item other = taxed("STANDARD", "18", "50.00", "7.00"); other.setSku("B");
        FulfilmentItem link = new FulfilmentItem(); link.setFulfilmentId(f.getId()); link.setOrderItemId(mine.getId());
        Instant from = Instant.now().minusSeconds(60), to = Instant.now().plusSeconds(60);
        when(fulfilments.findByStatusAndUpdatedAtGreaterThanEqualAndUpdatedAtLessThan("DELIVERED", from, to)).thenReturn(List.of(f));
        when(orders.findById(o.getId())).thenReturn(Optional.of(o)); when(fItems.findByFulfilmentIdIn(List.of(f.getId()))).thenReturn(List.of(link)); when(items.findByOrderIdOrderBySkuAsc(o.getId())).thenReturn(List.of(mine, other));
        var out = svc.deliveredItems(from, to);
        assertThat(out).hasSize(1); assertThat(out.get(0).get("sku")).isEqualTo("A"); assertThat(out.get(0).get("quantity")).isEqualTo(2);
    }
    @Test void deliveredItemsSkipsFulfilmentsWhoseOrderIsMissing() {
        Fulfilment f = fulfilment(UUID.randomUUID(), "DELIVERED", "s");
        when(fulfilments.findByStatusAndUpdatedAtGreaterThanEqualAndUpdatedAtLessThan(any(), any(), any())).thenReturn(List.of(f));
        assertThat(svc.deliveredItems(Instant.now(), Instant.now())).isEmpty();
    }
}
