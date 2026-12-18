package com.shop.order.repo;

import com.shop.order.domain.Entities.*;
import com.shop.order.domain.repo.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

/** JPA mappings and derived/JPQL/native queries against an in-memory database (schema generated from the entities). */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"})
class OrderRepositoryTest {
    @Autowired OrderRepository orders; @Autowired ItemRepository items; @Autowired FulfilmentRepository fulfilments; @Autowired FulfilmentItemRepository fItems;
    @Autowired AddressRepository addresses; @Autowired HistoryRepository history; @Autowired TestEntityManager em;

    private Order order(UUID user, String number, String status, String total) {
        Order o = new Order(); o.setId(UUID.randomUUID()); o.setOrderNumber(number); o.setUserId(user); o.setStatus(status); o.setSubtotal(new BigDecimal(total)); o.setTotal(new BigDecimal(total));
        o.setDiscountTotal(BigDecimal.ZERO); o.setShippingTotal(BigDecimal.ZERO); o.setTaxTotal(BigDecimal.ZERO); o.setCheckoutId(UUID.randomUUID()); o.setPaymentMethod("ONLINE");
        return orders.saveAndFlush(o);
    }

    @Test void persistSetsTimestampsAndDefaults() {
        Order o = order(UUID.randomUUID(), "ORD-1", "CONFIRMED", "10.00");
        assertThat(o.getCreatedAt()).isNotNull(); assertThat(o.getUpdatedAt()).isNotNull(); assertThat(o.getPaymentStatus()).isEqualTo("PENDING");
    }
    @Test void findByCheckoutIdIsIdempotencyLookup() {
        Order o = order(UUID.randomUUID(), "ORD-1", "CONFIRMED", "10.00");
        assertThat(orders.findByCheckoutId(o.getCheckoutId())).get().extracting(Order::getId).isEqualTo(o.getId());
        assertThat(orders.findByCheckoutId(UUID.randomUUID())).isEmpty();
    }
    @Test void findByIdAndUserIdDoesNotLeakOtherUsersOrders() {
        UUID owner = UUID.randomUUID(); Order o = order(owner, "ORD-1", "CONFIRMED", "10.00");
        assertThat(orders.findByIdAndUserId(o.getId(), owner)).isPresent();
        assertThat(orders.findByIdAndUserId(o.getId(), UUID.randomUUID())).isEmpty();
    }
    @Test void updateIncrementsOptimisticLockVersion() {
        Order o = order(UUID.randomUUID(), "ORD-1", "CONFIRMED", "10.00");
        int v = o.getVersion(); o.setStatus("PROCESSING"); orders.saveAndFlush(o);
        assertThat(o.getVersion()).isEqualTo(v + 1);
    }
    @Test void staleUpdateFailsWithOptimisticLocking() {
        Order o = order(UUID.randomUUID(), "ORD-1", "CONFIRMED", "10.00"); em.clear();
        Order a = orders.findById(o.getId()).orElseThrow(); em.detach(a);
        Order b = orders.findById(o.getId()).orElseThrow(); b.setStatus("PROCESSING"); orders.saveAndFlush(b); em.clear();
        a.setStatus("CANCELLED");
        assertThatThrownBy(() -> orders.saveAndFlush(a)).isInstanceOf(OptimisticLockingFailureException.class);
    }
    @Test void userOrdersAreNewestFirstAndPaginated() throws Exception {
        UUID u = UUID.randomUUID();
        for (int i = 1; i <= 5; i++) { order(u, "ORD-" + i, "CONFIRMED", "10.00"); Thread.sleep(3); }
        order(UUID.randomUUID(), "OTHER", "CONFIRMED", "10.00");
        Page<Order> p1 = orders.findByUserIdOrderByCreatedAtDesc(u, PageRequest.of(0, 2)), p3 = orders.findByUserIdOrderByCreatedAtDesc(u, PageRequest.of(2, 2)), p9 = orders.findByUserIdOrderByCreatedAtDesc(u, PageRequest.of(9, 2));
        assertThat(p1.getTotalElements()).isEqualTo(5); assertThat(p1.getTotalPages()).isEqualTo(3);
        assertThat(p1.getContent()).extracting(Order::getOrderNumber).containsExactly("ORD-5", "ORD-4");
        assertThat(p3.getContent()).extracting(Order::getOrderNumber).containsExactly("ORD-1");
        assertThat(p9.getContent()).isEmpty();
    }
    @Test void searchFiltersByStatusAndCaseInsensitiveOrderNumberAndEmptyMeansAll() {
        UUID u = UUID.randomUUID(); order(u, "ORD-1001", "CONFIRMED", "10.00"); order(u, "ORD-1002", "CANCELLED", "10.00"); order(u, "XYZ-9", "CONFIRMED", "10.00");
        PageRequest pr = PageRequest.of(0, 10, Sort.by("createdAt").descending());
        assertThat(orders.search("", "", pr).getTotalElements()).isEqualTo(3);
        assertThat(orders.search("CONFIRMED", "", pr).getTotalElements()).isEqualTo(2);
        assertThat(orders.search("", "ord-100", pr).getTotalElements()).isEqualTo(2);
        assertThat(orders.search("CANCELLED", "ord", pr).getContent()).extracting(Order::getOrderNumber).containsExactly("ORD-1002");
        assertThat(orders.search("DELIVERED", "", pr).getContent()).isEmpty();
    }
    @Test void staleUnpaidOrdersAreFoundByCutoffAndOtherStatusesAreIgnored() {
        order(UUID.randomUUID(), "OLD", "PENDING_PAYMENT", "10.00"); order(UUID.randomUUID(), "NEW", "PENDING_PAYMENT", "10.00"); order(UUID.randomUUID(), "PAID", "CONFIRMED", "10.00");
        assertThat(orders.findByStatusAndCreatedAtBefore("PENDING_PAYMENT", Instant.now().plus(1, ChronoUnit.MINUTES))).hasSize(2);
        assertThat(orders.findByStatusAndCreatedAtBefore("PENDING_PAYMENT", Instant.now().minus(1, ChronoUnit.HOURS))).isEmpty();
    }
    @Test void countAndRevenueExcludeCancelledAndPendingPayment() {
        order(UUID.randomUUID(), "A", "CONFIRMED", "100.00"); order(UUID.randomUUID(), "B", "DELIVERED", "50.50"); order(UUID.randomUUID(), "C", "CANCELLED", "999.00"); order(UUID.randomUUID(), "D", "PENDING_PAYMENT", "999.00");
        assertThat(orders.revenue()).isEqualByComparingTo("150.50"); assertThat(orders.countByStatus("CANCELLED")).isEqualTo(1); assertThat(orders.countByStatus("SHIPPED")).isZero();
    }
    @Test void revenueIsZeroWhenThereAreNoOrders() { assertThat(orders.revenue()).isEqualByComparingTo("0"); }
    // orders.daily(..) uses PostgreSQL-only 'group by 1'; it is covered against real PostgreSQL in OrderPostgresIntegrationTest.

    private Item item(UUID orderId, String sku) { Item i = new Item(); i.setId(UUID.randomUUID()); i.setOrderId(orderId); i.setSku(sku); i.setProductId("p-" + sku); i.setSellerId("s1"); i.setTitle("t"); i.setQuantity(1); i.setUnitPrice(BigDecimal.TEN); i.setLineTotal(BigDecimal.TEN); i.setDiscountAmount(BigDecimal.ZERO); i.setTaxAmount(BigDecimal.ZERO); return items.saveAndFlush(i); }
    @Test void itemsComeBackSortedBySkuAndSupportBulkLookup() {
        Order a = order(UUID.randomUUID(), "A", "CONFIRMED", "1.00"), b = order(UUID.randomUUID(), "B", "CONFIRMED", "1.00");
        item(a.getId(), "Z"); item(a.getId(), "A"); item(b.getId(), "M");
        assertThat(items.findByOrderIdOrderBySkuAsc(a.getId())).extracting(Item::getSku).containsExactly("A", "Z");
        assertThat(items.findByOrderIdIn(List.of(a.getId(), b.getId()))).hasSize(3);
        assertThat(items.findByOrderIdOrderBySkuAsc(UUID.randomUUID())).isEmpty();
    }
    @Test void itemDefaultsToStandardTaxClassWithZeroRate() { Item i = item(order(UUID.randomUUID(), "A", "CONFIRMED", "1.00").getId(), "S"); assertThat(i.getTaxClass()).isEqualTo("STANDARD"); assertThat(i.getTaxRate()).isEqualByComparingTo("0"); }
    @Test void deliveredCountOnlyCountsDeliveredFulfilmentsOfThatUserAndProduct() {
        UUID user = UUID.randomUUID(); Order o = order(user, "A", "DELIVERED", "10.00"); Item it = item(o.getId(), "S");
        Fulfilment f = new Fulfilment(); f.setId(UUID.randomUUID()); f.setOrderId(o.getId()); f.setSellerId("s1"); f.setStatus("SHIPPED"); f.setShippingFee(BigDecimal.ZERO); f.setSubtotal(BigDecimal.TEN); fulfilments.saveAndFlush(f);
        FulfilmentItem fi = new FulfilmentItem(); fi.setId(UUID.randomUUID()); fi.setFulfilmentId(f.getId()); fi.setOrderItemId(it.getId()); fi.setQuantity(1); fItems.saveAndFlush(fi);
        assertThat(items.deliveredCount(user, "p-S")).isZero();
        f.setStatus("DELIVERED"); fulfilments.saveAndFlush(f);
        assertThat(items.deliveredCount(user, "p-S")).isEqualTo(1); assertThat(items.deliveredCount(UUID.randomUUID(), "p-S")).isZero(); assertThat(items.deliveredCount(user, "other")).isZero();
    }
    @Test void fulfilmentQueriesFilterBySellerAndStatusAndPaginate() {
        Order o = order(UUID.randomUUID(), "A", "CONFIRMED", "1.00");
        for (String[] s : new String[][]{{"s1", "PENDING"}, {"s1", "PENDING"}, {"s1", "PACKED"}, {"s2", "PENDING"}}) { Fulfilment f = new Fulfilment(); f.setId(UUID.randomUUID()); f.setOrderId(o.getId()); f.setSellerId(s[0]); f.setStatus(s[1]); f.setShippingFee(BigDecimal.ZERO); f.setSubtotal(BigDecimal.ONE); fulfilments.saveAndFlush(f); }
        assertThat(fulfilments.countBySellerIdAndStatus("s1", "PENDING")).isEqualTo(2); assertThat(fulfilments.countBySellerIdAndStatus("s9", "PENDING")).isZero();
        assertThat(fulfilments.findBySellerIdOrderByCreatedAtDesc("s1", PageRequest.of(0, 2)).getTotalElements()).isEqualTo(3);
        assertThat(fulfilments.findBySellerIdAndStatusOrderByCreatedAtDesc("s1", "PACKED", PageRequest.of(0, 5)).getContent()).hasSize(1);
        assertThat(fulfilments.findByOrderId(o.getId())).hasSize(4);
    }
    @Test void addressIsLookedUpByOrder() {
        Order o = order(UUID.randomUUID(), "A", "CONFIRMED", "1.00"); Address a = new Address(); a.setId(UUID.randomUUID()); a.setOrderId(o.getId()); a.setRecipientName("R"); a.setPhone("9"); a.setLine1("l"); a.setCity("c"); a.setState("s"); a.setPostalCode("600001"); addresses.saveAndFlush(a);
        assertThat(addresses.findByOrderId(o.getId())).get().extracting(Address::getCountry).isEqualTo("IN"); assertThat(addresses.findByOrderId(UUID.randomUUID())).isEmpty();
    }
    @Test void historyIsReturnedOldestFirst() throws Exception {
        Order o = order(UUID.randomUUID(), "A", "CONFIRMED", "1.00");
        for (String to : List.of("CONFIRMED", "PROCESSING", "SHIPPED")) { History h = new History(); h.setId(UUID.randomUUID()); h.setOrderId(o.getId()); h.setToStatus(to); h.setActor("t"); history.saveAndFlush(h); Thread.sleep(3); }
        assertThat(history.findByOrderIdOrderByCreatedAtAsc(o.getId())).extracting(History::getToStatus).containsExactly("CONFIRMED", "PROCESSING", "SHIPPED");
    }
}
