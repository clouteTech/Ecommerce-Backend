package com.shop.notification.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.notification.NotificationDbSupport;
import com.shop.notification.config.AppProps;
import com.shop.notification.config.TemplateSeeder;
import com.shop.notification.domain.Entities.Notification;
import com.shop.notification.domain.Entities.Template;
import com.shop.notification.domain.repo.NotificationRepository;
import com.shop.notification.domain.repo.TemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Event routing, templates, e-mail delivery and the inbox, with real repositories on real PostgreSQL.
 * Only the other services and the SMTP sender are mocked, and no Kafka consumer is started.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class NotificationServiceDatabaseTest extends NotificationDbSupport {
    static final ObjectMapper JSON = new ObjectMapper();

    @Autowired TemplateRepository templates;
    @Autowired NotificationRepository notifications;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager ptm;

    InternalClient authz = mock(InternalClient.class), identity = mock(InternalClient.class), customer = mock(InternalClient.class), seller = mock(InternalClient.class), orders = mock(InternalClient.class);
    JavaMailSender mail = mock(JavaMailSender.class);
    TransactionTemplate tx;
    NotificationService svc;
    final Set<String> granted = new HashSet<>();
    final Map<UUID, String> emails = new HashMap<>();
    final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
    final AuthUser otherAdmin = new AuthUser(UUID.randomUUID(), "SUPER_ADMIN", List.of("SUPER_ADMIN"));

    @BeforeEach
    void setUp() {
        wipe(jdbc);
        new TemplateSeeder(templates).run(null);
        tx = new TransactionTemplate(ptm);
        granted.clear(); granted.addAll(Set.of("MANAGE_PLATFORM_CONFIG", "VIEW_AUDIT_LOGS")); emails.clear();
        reset(authz, identity, customer, seller, orders, mail);
        AppProps props = new AppProps("unused-secret-unused-secret-unused-1", 900, "internal-key-0123456789", "http://127.0.0.1:1", "http://127.0.0.1:1", "http://127.0.0.1:1", "http://127.0.0.1:1", "http://127.0.0.1:1", "no-reply@shop.local", "http://app.test");
        svc = new NotificationService(templates, notifications, mail, props, JSON, jdbc, authz, identity, customer, seller, orders, "");
        when(authz.post(anyString(), any(), eq(NotificationService.Decision.class))).thenAnswer(inv -> {
            String permission = (String) ((Map<?, ?>) inv.getArgument(1)).get("permission");
            return new NotificationService.Decision(granted.contains(permission), "test", "p");
        });
        when(identity.get(anyString(), eq(NotificationService.UserInfo.class))).thenAnswer(inv -> {
            UUID id = UUID.fromString(((String) inv.getArgument(0)).substring("/api/internal/identity/users/".length()));
            if (!emails.containsKey(id)) throw ApiException.notFound("USER_NOT_FOUND", "no such user");
            return new NotificationService.UserInfo(id, emails.get(id), "user", "CUSTOMER", "ACTIVE");
        });
    }

    // ---- helpers ----

    private UUID user(String email) { UUID id = UUID.randomUUID(); emails.put(id, email); return id; }
    private EventEnvelope event(String type, String data) throws Exception {
        return new EventEnvelope(UUID.randomUUID(), type, 1, Instant.now(), "test", UUID.randomUUID().toString(), JSON.readTree(data));
    }
    private void handle(EventEnvelope e) { tx.executeWithoutResult(s -> svc.handle(e)); }
    private long processed(String where) { return jdbc.queryForObject("select count(*) from processed_events " + where, Long.class); }
    private int readAll(AuthUser u) { return tx.execute(s -> svc.readAll(u)); }
    private long count(String where) { return jdbc.queryForObject("select count(*) from notifications " + where, Long.class); }
    private ApiException fails(Runnable r) { return assertThrows(ApiException.class, r::run); }
    private List<Notification> forUser(UUID id, String channel) { return notifications.findAll().stream().filter(n -> id.equals(n.getUserId()) && channel.equals(n.getChannel())).toList(); }
    private AuthUser person(UUID id) { return new AuthUser(id, "CUSTOMER", List.of("CUSTOMER")); }

    private Notification inApp(UUID userId, String audience, String status, Instant createdAt) {
        Notification n = new Notification(); n.setId(UUID.randomUUID()); n.setUserId(userId); n.setAudience(audience); n.setChannel("IN_APP"); n.setTemplateCode("ORDER_STATUS"); n.setTitle("t"); n.setBody("b"); n.setStatus(status); n.setDedupeKey(UUID.randomUUID().toString());
        n = notifications.save(n);
        jdbc.update("update notifications set created_at = ? where id = ?", java.sql.Timestamp.from(createdAt), n.getId());
        return n;
    }
    private Notification email(UUID userId, String status) {
        Notification n = new Notification(); n.setId(UUID.randomUUID()); n.setUserId(userId); n.setAudience("USER"); n.setChannel("EMAIL"); n.setTemplateCode("ORDER_PAID"); n.setTitle("t"); n.setBody("b"); n.setStatus(status); n.setDedupeKey(UUID.randomUUID().toString());
        return notifications.save(n);
    }

    // ---- which events notify whom ----

    @Test
    void orderCreatedNotifiesOnlyOnceTheOrderIsConfirmed() throws Exception {
        List<NotificationService.Rule> confirmed = svc.rulesFor(event("OrderCreated", "{\"orderId\":\"o1\",\"status\":\"CONFIRMED\"}"));
        assertEquals(List.of("ORDER_PLACED", "NEW_ORDER"), confirmed.stream().map(NotificationService.Rule::template).toList());
        assertEquals(NotificationService.Who.CUSTOMER, confirmed.get(0).who());
        assertEquals(NotificationService.Who.SELLERS, confirmed.get(1).who());
        assertEquals("/orders/o1", confirmed.get(0).link());
        assertTrue(svc.rulesFor(event("OrderCreated", "{\"orderId\":\"o1\",\"status\":\"PENDING_PAYMENT\"}")).isEmpty());
        assertTrue(svc.rulesFor(event("OrderCreated", "{\"orderId\":\"o1\"}")).isEmpty());
    }

    @Test
    void returnsRefundsAndAdminAlertsRouteToTheRightAudience() throws Exception {
        assertEquals(List.of(NotificationService.Who.CUSTOMER, NotificationService.Who.SELLER), svc.rulesFor(event("ReturnRequested", "{\"returnId\":\"r1\"}")).stream().map(NotificationService.Rule::who).toList());
        assertTrue(svc.rulesFor(event("ReturnApproved", "{\"returnId\":\"r1\"}")).get(0).email(), "approval and rejection are e-mailed");
        assertTrue(svc.rulesFor(event("ReturnRejected", "{\"returnId\":\"r1\"}")).get(0).email());
        assertFalse(svc.rulesFor(event("ReturnReceived", "{\"returnId\":\"r1\"}")).get(0).email(), "intermediate steps are in-app only");
        assertEquals(1, svc.rulesFor(event("RefundCompleted", "{\"returnId\":\"r1\",\"userId\":\"u\"}")).size());
        assertTrue(svc.rulesFor(event("RefundCompleted", "{\"returnId\":\"r1\"}")).isEmpty(), "no customer on the event, nobody to tell");
        NotificationService.Rule failed = svc.rulesFor(event("RefundFailed", "{}")).get(0);
        assertEquals(NotificationService.Who.ADMINS, failed.who());
        assertFalse(failed.email());
    }

    @Test
    void unknownEventTypesProduceNoRules() throws Exception {
        for (String t : List.of("SomethingNew", "", "ordercreated", "OrderPlaced")) assertTrue(svc.rulesFor(event(t, "{}")).isEmpty(), t);
    }

    @Test
    void shippingAndStatusEventsRouteToTheCustomer() throws Exception {
        for (String t : List.of("OrderProcessing", "OrderShipped", "OrderDelivered")) {
            NotificationService.Rule r = svc.rulesFor(event(t, "{\"orderId\":\"o9\"}")).get(0);
            assertEquals("ORDER_STATUS", r.template()); assertFalse(r.email(), t);
        }
        assertEquals("SHIPMENT_CREATED", svc.rulesFor(event("ShipmentCreated", "{\"orderId\":\"o9\"}")).get(0).template());
        assertEquals("SHIPMENT_DELIVERED", svc.rulesFor(event("ShipmentDelivered", "{\"orderId\":\"o9\"}")).get(0).template());
        assertEquals("PAYMENT_FAILED", svc.rulesFor(event("PaymentFailed", "{\"orderId\":\"o9\"}")).get(0).template());
    }

    // ---- placeholders and variables ----

    @Test
    void placeholdersAreFilledAndMissingOnesBecomeEmpty() {
        assertEquals("Order ORD-1 for Rs. 10.00", NotificationService.fill("Order {{orderNumber}} for {{totalFormatted}}", Map.of("orderNumber", "ORD-1", "totalFormatted", "Rs. 10.00"), false));
        assertEquals("Cancelled.", NotificationService.fill("Cancelled. {{reason}}", Map.of(), false));
        assertEquals("a b", NotificationService.fill("a   {{x}}   b", Map.of(), false), "gaps left by empty values are collapsed");
        assertEquals("{{ spaced }} stays", NotificationService.fill("{{ spaced }} stays", Map.of("spaced", "no"), false), "only {{word}} is a placeholder");
    }

    @Test
    void valuesWithRegexSpecialCharactersAreInsertedLiterally() {
        assertEquals("Total $1 and \\n and $", NotificationService.fill("Total {{a}} and {{b}} and {{c}}", Map.of("a", "$1", "b", "\\n", "c", "$"), false));
    }

    @Test
    void escapingNeutralisesHtmlWhenAsked() {
        Map<String, String> v = Map.of("title", "<script>alert(1)</script>");
        assertEquals("&lt;script&gt;alert(1)&lt;/script&gt;", NotificationService.fill("{{title}}", v, true));
        assertEquals("<script>alert(1)</script>", NotificationService.fill("{{title}}", v, false));
    }

    @Test
    void eventDataBecomesTemplateVariables() throws Exception {
        Map<String, String> v = svc.vars(event("OrderPaid", "{\"orderNumber\":\"ORD-7\",\"total\":\"1234.5\",\"amount\":\"99.995\",\"status\":\"OUT_FOR_DELIVERY\",\"nested\":{\"a\":1},\"list\":[1,2]}"));
        assertEquals("ORD-7", v.get("orderNumber"));
        assertEquals("Rs. 1234.50", v.get("totalFormatted"));
        assertEquals("Rs. 100.00", v.get("amountFormatted"), "half-up to the paisa");
        assertEquals("out for delivery", v.get("statusLabel"));
        assertEquals("OrderPaid", v.get("type"));
        assertFalse(v.containsKey("nested"));
        assertFalse(v.containsKey("list"));
        assertEquals("", v.get("reason"));
    }

    @Test
    void returnEventsExposeTheReturnStatus() throws Exception {
        assertEquals("approved", svc.vars(event("ReturnApproved", "{}")).get("returnStatus"));
        assertEquals("cancelled", svc.vars(event("ReturnCancelled", "{}")).get("returnStatus"));
        assertFalse(svc.vars(event("OrderPaid", "{}")).containsKey("returnStatus"));
    }

    @Test
    void aNonNumericTotalIsRejectedRatherThanPrintedAsGarbage() throws Exception {
        assertThrows(NumberFormatException.class, () -> svc.vars(event("OrderPaid", "{\"total\":\"abc\"}")));
    }

    // ---- delivery ----

    @Test
    void aPaidOrderNotifiesTheCustomerAndEachSellerInAppAndByEmail() throws Exception {
        UUID buyer = user("buyer@x.test"), u1 = user("s1@x.test"), u2 = user("s2@x.test");
        when(seller.get("/api/internal/seller/s1", NotificationService.SellerInfo.class)).thenReturn(new NotificationService.SellerInfo(UUID.randomUUID(), "Shop 1", u1));
        when(seller.get("/api/internal/seller/s2", NotificationService.SellerInfo.class)).thenReturn(new NotificationService.SellerInfo(UUID.randomUUID(), "Shop 2", u2));
        handle(event("OrderPaid", "{\"orderId\":\"o1\",\"userId\":\"" + buyer + "\",\"orderNumber\":\"ORD-1\",\"total\":\"250\",\"sellerIds\":[\"s1\",\"s2\"]}"));

        assertEquals(6, count(""));
        for (UUID u : List.of(buyer, u1, u2)) { assertEquals(1, forUser(u, "IN_APP").size()); assertEquals(1, forUser(u, "EMAIL").size()); }
        Notification mine = forUser(buyer, "IN_APP").get(0);
        assertEquals("UNREAD", mine.getStatus()); assertEquals("Payment received for ORD-1", mine.getTitle()); assertTrue(mine.getBody().contains("Rs. 250.00")); assertEquals("/orders/o1", mine.getLink()); assertEquals("USER", mine.getAudience());
        assertEquals("New order ORD-1", forUser(u1, "IN_APP").get(0).getTitle());
        assertEquals("SENT", forUser(buyer, "EMAIL").get(0).getStatus());
        verify(mail, times(3)).send(any(SimpleMailMessage.class));
        verify(customer, times(1)).get(anyString(), eq(JsonNode.class));   // only the customer's preferences are consulted
    }

    @Test
    void theEmailCarriesTheSenderRecipientSubjectAndAnAbsoluteLink() throws Exception {
        UUID buyer = user("buyer@x.test");
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\",\"orderNumber\":\"ORD-5\"}"));
        ArgumentCaptor<SimpleMailMessage> m = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(m.capture());
        assertEquals("no-reply@shop.local", m.getValue().getFrom());
        assertArrayEquals(new String[]{"buyer@x.test"}, m.getValue().getTo());
        assertEquals("Payment failed for ORD-5", m.getValue().getSubject());
        assertTrue(m.getValue().getText().contains("did not go through"));
        assertTrue(m.getValue().getText().contains("Open: http://app.test/orders/o5"));
        assertTrue(m.getValue().getText().endsWith("- MarketHub"));
        Notification row = forUser(buyer, "EMAIL").get(0);
        assertEquals("buyer@x.test", row.getEmailTo()); assertNull(row.getError());
    }

    @Test
    void aReplayedEventNeverNotifiesTwice() throws Exception {
        UUID buyer = user("buyer@x.test");
        EventEnvelope e = event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\",\"orderNumber\":\"ORD-5\"}");
        handle(e); handle(e);
        assertEquals(2, count(""));
        assertEquals(1, processed("where event_id = '" + e.eventId() + "'"));
        verify(mail, times(1)).send(any(SimpleMailMessage.class));
        // even if the processed-event record were lost, the per-recipient key still blocks a duplicate
        jdbc.update("delete from processed_events");
        handle(e);
        assertEquals(2, count(""));
        verify(mail, times(1)).send(any(SimpleMailMessage.class));
    }

    @Test
    void eachDistinctEventNotifiesAgain() throws Exception {
        UUID buyer = user("buyer@x.test");
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\"}"));
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\"}"));
        assertEquals(4, count(""));
    }

    @Test
    void unknownEventsAreRecordedAsProcessedAndNotifyNobody() throws Exception {
        EventEnvelope e = event("SomethingNew", "{\"userId\":\"" + user("a@x.test") + "\"}");
        handle(e);
        assertEquals(0, count(""));
        assertEquals(1, processed("where event_id = '" + e.eventId() + "'"));
        verifyNoInteractions(mail);
    }

    @Test
    void aCustomerWhoTurnedOffOrderUpdatesGetsOnlyTheInAppMessage() throws Exception {
        UUID buyer = user("buyer@x.test");
        when(customer.get("/api/internal/customer/" + buyer + "/preferences", JsonNode.class)).thenReturn(JSON.readTree("{\"orderUpdates\":false}"));
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\"}"));
        assertEquals(1, forUser(buyer, "IN_APP").size());
        assertEquals(0, forUser(buyer, "EMAIL").size());
        verifyNoInteractions(mail);
    }

    @Test
    void aMissingPreferenceOrAnUnreachablePreferenceServiceDefaultsToNotifying() throws Exception {
        UUID a = user("a@x.test"), b = user("b@x.test");
        when(customer.get("/api/internal/customer/" + a + "/preferences", JsonNode.class)).thenReturn(JSON.readTree("{}"));
        when(customer.get("/api/internal/customer/" + b + "/preferences", JsonNode.class)).thenThrow(ApiException.notFound("X", "down"));
        handle(event("PaymentFailed", "{\"orderId\":\"o1\",\"userId\":\"" + a + "\"}"));
        handle(event("PaymentFailed", "{\"orderId\":\"o2\",\"userId\":\"" + b + "\"}"));
        assertEquals(1, forUser(a, "EMAIL").size());
        assertEquals(1, forUser(b, "EMAIL").size());
    }

    @Test
    void sellerEmailsIgnoreTheCustomersOptOut() throws Exception {
        UUID sellerUser = user("seller@x.test");
        handle(event("ProductSubmitted", "{}"));   // admins only: no email, no preference lookup
        handle(event("SellerStatusChanged", "{\"sellerId\":\"s1\",\"userId\":\"" + sellerUser + "\",\"status\":\"APPROVED\"}"));
        assertEquals(1, forUser(sellerUser, "EMAIL").size());
        assertEquals("Your seller account is approved", forUser(sellerUser, "IN_APP").get(0).getTitle());
        verifyNoInteractions(customer);
    }

    @Test
    void whenTheCustomerHasNoEmailTheInAppMessageStillArrives() throws Exception {
        UUID buyer = UUID.randomUUID();   // unknown to the identity service
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\"}"));
        assertEquals(1, forUser(buyer, "IN_APP").size());
        assertEquals(0, forUser(buyer, "EMAIL").size());
        verifyNoInteractions(mail);
    }

    @Test
    void aFailingMailServerIsRecordedAndNeverLosesTheInAppMessage() throws Exception {
        UUID buyer = user("buyer@x.test");
        doThrow(new MailSendException("x".repeat(500))).when(mail).send(any(SimpleMailMessage.class));
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\"}"));
        Notification failed = forUser(buyer, "EMAIL").get(0);
        assertEquals("FAILED", failed.getStatus());
        assertEquals(300, failed.getError().length(), "stored errors fit the 300-character column");
        assertEquals(1, forUser(buyer, "IN_APP").size());
    }

    @Test
    void aMailErrorWithoutAMessageGetsAGenericDescription() throws Exception {
        UUID buyer = user("buyer@x.test");
        doThrow(new RuntimeException()).when(mail).send(any(SimpleMailMessage.class));
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\"}"));
        assertEquals("mail error", forUser(buyer, "EMAIL").get(0).getError());
    }

    @Test
    void anInactiveEmailTemplateFallsBackToTheInAppWording() throws Exception {
        UUID buyer = user("buyer@x.test");
        jdbc.update("update notification_templates set subject = 'EMAIL ONLY {{orderNumber}}', status = 'INACTIVE' where code = 'PAYMENT_FAILED' and channel = 'EMAIL'");
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\",\"orderNumber\":\"ORD-5\"}"));
        ArgumentCaptor<SimpleMailMessage> m = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(m.capture());
        assertEquals("Payment failed for ORD-5", m.getValue().getSubject());
    }

    @Test
    void whenEveryTemplateForACodeIsInactiveNothingIsSent() throws Exception {
        UUID buyer = user("buyer@x.test");
        jdbc.update("update notification_templates set status = 'INACTIVE' where code = 'PAYMENT_FAILED'");
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\"}"));
        assertEquals(0, count(""));
        verifyNoInteractions(mail);
    }

    @Test
    void anInactiveInAppTemplateStillAllowsTheEmail() throws Exception {
        UUID buyer = user("buyer@x.test");
        jdbc.update("update notification_templates set status = 'INACTIVE' where code = 'PAYMENT_FAILED' and channel = 'IN_APP'");
        handle(event("PaymentFailed", "{\"orderId\":\"o5\",\"userId\":\"" + buyer + "\"}"));
        assertEquals(0, forUser(buyer, "IN_APP").size());
        assertEquals(1, forUser(buyer, "EMAIL").size());
    }

    @Test
    void adminAlertsAreOneSharedFeedWithoutAnEmail() throws Exception {
        handle(event("RefundFailed", "{\"returnId\":\"r1\"}"));
        List<Notification> all = notifications.findAll();
        assertEquals(1, all.size());
        Notification n = all.get(0);
        assertNull(n.getUserId()); assertEquals("ADMINS", n.getAudience()); assertEquals("IN_APP", n.getChannel()); assertEquals("/admin/refunds", n.getLink()); assertEquals("UNREAD", n.getStatus());
        verifyNoInteractions(mail, identity, customer);
    }

    @Test
    void theCustomerIsLookedUpFromTheOrderWhenTheEventHasNoUser() throws Exception {
        UUID buyer = user("buyer@x.test");
        when(orders.get("/api/internal/orders/o8", JsonNode.class)).thenReturn(JSON.readTree("{\"order\":{\"userId\":\"" + buyer + "\"}}"));
        handle(event("OrderCancelled", "{\"orderId\":\"o8\",\"orderNumber\":\"ORD-8\",\"reason\":\"Changed my mind\"}"));
        assertEquals("Order ORD-8 cancelled", forUser(buyer, "IN_APP").get(0).getTitle());
        assertTrue(forUser(buyer, "IN_APP").get(0).getBody().contains("Changed my mind"));
    }

    @Test
    void whenTheOrderServiceIsDownTheEventIsRolledBackSoARetryCanSucceed() throws Exception {
        UUID buyer = user("buyer@x.test");
        EventEnvelope e = event("OrderCancelled", "{\"orderId\":\"o8\",\"orderNumber\":\"ORD-8\"}");
        when(orders.get("/api/internal/orders/o8", JsonNode.class)).thenThrow(ApiException.notFound("DOWN", "order service down"));
        assertThrows(ApiException.class, () -> handle(e));
        assertEquals(0, processed(""), "the processed marker was rolled back");
        assertEquals(0, count(""));
        doReturn(JSON.readTree("{\"order\":{\"userId\":\"" + buyer + "\"}}")).when(orders).get("/api/internal/orders/o8", JsonNode.class);
        handle(e);
        assertEquals(1, forUser(buyer, "IN_APP").size());
    }

    @Test
    void anEventForNobodyKnownDoesNotNotify() throws Exception {
        handle(event("PaymentFailed", "{}"));                 // no user and no order
        handle(event("LowStockDetected", "{\"sku\":\"S1\"}")); // no seller
        assertEquals(0, count(""));
    }

    @Test
    void aSellerWithAKnownUserIdNeedsNoLookupButANullStringDoes() throws Exception {
        UUID known = user("k@x.test"), looked = user("l@x.test");
        handle(event("ProductApproved", "{\"productId\":\"p1\",\"title\":\"Mug\",\"status\":\"APPROVED\",\"sellerId\":\"s1\",\"userId\":\"" + known + "\"}"));
        verifyNoInteractions(seller);
        assertEquals("Mug: approved", forUser(known, "IN_APP").get(0).getTitle());
        when(seller.get("/api/internal/seller/s2", NotificationService.SellerInfo.class)).thenReturn(new NotificationService.SellerInfo(UUID.randomUUID(), "Shop", looked));
        handle(event("LowStockDetected", "{\"sku\":\"S1\",\"available\":2,\"sellerId\":\"s2\",\"userId\":\"null\"}"));
        assertEquals("Low stock: S1", forUser(looked, "IN_APP").get(0).getTitle());
        assertTrue(forUser(looked, "IN_APP").get(0).getBody().contains("Only 2 units"));
    }

    // ---- inbox ----

    @Test
    void theInboxShowsOnlyMyInAppMessagesNewestFirst() {
        UUID me = UUID.randomUUID(), someone = UUID.randomUUID();
        Instant now = Instant.now();
        Notification old = inApp(me, "USER", "UNREAD", now.minus(2, ChronoUnit.HOURS)), recent = inApp(me, "USER", "UNREAD", now.minus(1, ChronoUnit.HOURS));
        inApp(someone, "USER", "UNREAD", now);
        email(me, "SENT");
        inApp(null, "ADMINS", "UNREAD", now);
        NotificationService.PageResult<Notification> page = svc.inbox(person(me), false, 0, 15);
        assertEquals(List.of(recent.getId(), old.getId()), page.items().stream().map(Notification::getId).toList());
        assertEquals(2, page.total()); assertEquals(1, page.totalPages());
        assertEquals(2, svc.unread(person(me)));
    }

    @Test
    void adminsAlsoSeeTheSharedAdminFeedButOthersDoNot() {
        UUID customerId = UUID.randomUUID();
        inApp(null, "ADMINS", "UNREAD", Instant.now());
        inApp(admin.userId(), "USER", "UNREAD", Instant.now().minusSeconds(5));
        assertEquals(2, svc.inbox(admin, false, 0, 15).total());
        assertEquals(1, svc.inbox(otherAdmin, false, 0, 15).total(), "another admin sees the shared item only");
        assertEquals(1, svc.unread(otherAdmin));
        assertEquals(0, svc.inbox(person(customerId), false, 0, 15).total());
        assertEquals(0, svc.unread(person(customerId)));
    }

    @Test
    void theUnreadFilterHidesReadMessages() {
        UUID me = UUID.randomUUID();
        inApp(me, "USER", "UNREAD", Instant.now());
        Notification read = inApp(me, "USER", "READ", Instant.now().minusSeconds(10));
        jdbc.update("update notifications set read_at = now() where id = ?", read.getId());
        assertEquals(2, svc.inbox(person(me), false, 0, 15).total());
        assertEquals(1, svc.inbox(person(me), true, 0, 15).total());
        assertEquals(1, svc.unread(person(me)));
    }

    @Test
    void pagingIsClampedAndSplitsResults() {
        UUID me = UUID.randomUUID();
        for (int i = 0; i < 7; i++) inApp(me, "USER", "UNREAD", Instant.now().minusSeconds(i));
        NotificationService.PageResult<Notification> p = svc.inbox(person(me), false, 1, 3);
        assertEquals(3, p.items().size()); assertEquals(1, p.page()); assertEquals(3, p.totalPages()); assertEquals(7, p.total());
        assertEquals(1, svc.inbox(person(me), false, 2, 3).items().size());
        assertEquals(0, svc.inbox(person(me), false, 9, 3).items().size());
        assertEquals(1, svc.inbox(person(me), false, 0, 0).size(), "size below 1 is raised to 1");
        assertEquals(1, svc.inbox(person(me), false, 0, -4).size());
        assertEquals(50, svc.inbox(person(me), false, 0, 5000).size(), "size is capped at 50");
        assertEquals(0, svc.inbox(person(me), false, -3, 3).page(), "a negative page is treated as the first page");
    }

    @Test
    void markingMineReadStampsItOnceAndKeepsTheFirstTimestamp() throws Exception {
        UUID me = UUID.randomUUID();
        Notification n = inApp(me, "USER", "UNREAD", Instant.now());
        tx.executeWithoutResult(s -> svc.read(person(me), n.getId()));
        Notification after = notifications.findById(n.getId()).orElseThrow();
        assertEquals("READ", after.getStatus()); assertNotNull(after.getReadAt());
        Instant first = after.getReadAt();
        Thread.sleep(5);
        tx.executeWithoutResult(s -> svc.read(person(me), n.getId()));
        assertEquals(first, notifications.findById(n.getId()).orElseThrow().getReadAt());
        assertEquals(0, svc.unread(person(me)));
    }

    @Test
    void nobodyCanReadAnotherUsersNotificationOrAnEmailRow() {
        UUID me = UUID.randomUUID(), other = UUID.randomUUID();
        Notification theirs = inApp(other, "USER", "UNREAD", Instant.now()), myEmail = email(me, "SENT");
        assertEquals("NOTIFICATION_NOT_FOUND", fails(() -> tx.executeWithoutResult(s -> svc.read(person(me), theirs.getId()))).code());
        assertEquals(HttpStatus.NOT_FOUND, fails(() -> tx.executeWithoutResult(s -> svc.read(person(me), myEmail.getId()))).status());
        assertEquals("NOTIFICATION_NOT_FOUND", fails(() -> tx.executeWithoutResult(s -> svc.read(person(me), UUID.randomUUID()))).code());
        assertNull(notifications.findById(theirs.getId()).orElseThrow().getReadAt(), "the other user's message is untouched");
    }

    @Test
    void onlyAdminsMayReadTheSharedAdminFeed() {
        Notification shared = inApp(null, "ADMINS", "UNREAD", Instant.now());
        assertEquals(404, fails(() -> tx.executeWithoutResult(s -> svc.read(person(UUID.randomUUID()), shared.getId()))).status().value());
        tx.executeWithoutResult(s -> svc.read(admin, shared.getId()));
        assertEquals("READ", notifications.findById(shared.getId()).orElseThrow().getStatus());
    }

    @Test
    void readAllMarksOnlyMyUnreadMessages() {
        UUID me = UUID.randomUUID(), other = UUID.randomUUID();
        inApp(me, "USER", "UNREAD", Instant.now()); inApp(me, "USER", "UNREAD", Instant.now()); inApp(other, "USER", "UNREAD", Instant.now());
        Notification email = email(me, "SENT");
        assertEquals(2, readAll(person(me)));
        assertEquals(0, svc.unread(person(me)));
        assertEquals(1, svc.unread(person(other)));
        assertNull(notifications.findById(email.getId()).orElseThrow().getReadAt(), "e-mail records are not inbox items");
        assertEquals(0, readAll(person(me)), "nothing left to mark");
    }

    @Test
    void anAdminsReadAllAlsoClearsTheSharedFeed() {
        inApp(null, "ADMINS", "UNREAD", Instant.now());
        assertEquals(1, readAll(admin));
        assertEquals(0, svc.unread(otherAdmin), "the shared item is read for every admin");
    }

    // ---- admin ----

    @Test
    void templatesNeedTheManageConfigPermissionAndFailClosed() {
        assertEquals(38, svc.templates(admin).size());
        granted.remove("MANAGE_PLATFORM_CONFIG");
        assertEquals("PERMISSION_DENIED", fails(() -> svc.templates(admin)).code());
        assertEquals(HttpStatus.FORBIDDEN, fails(() -> svc.updateTemplate(admin, UUID.randomUUID(), "abc", "abcd", "ACTIVE")).status());
        when(authz.post(anyString(), any(), eq(NotificationService.Decision.class))).thenReturn(null);
        assertEquals("PERMISSION_DENIED", fails(() -> svc.templates(admin)).code(), "no answer from the authorization service means no access");
    }

    @Test
    void templatesAreListedByCodeThenChannel() {
        List<Template> all = svc.templates(admin);
        for (int i = 1; i < all.size(); i++) {
            Template a = all.get(i - 1), b = all.get(i);
            int c = a.getCode().compareTo(b.getCode());
            assertTrue(c < 0 || (c == 0 && a.getChannel().compareTo(b.getChannel()) < 0), a.getCode() + "/" + a.getChannel() + " before " + b.getCode() + "/" + b.getChannel());
        }
    }

    @Test
    void anAdminCanEditATemplateWithKnownPlaceholders() {
        Template t = templates.findByCodeAndChannel("ORDER_PLACED", "EMAIL").orElseThrow();
        Template saved = svc.updateTemplate(admin, t.getId(), "  Hello {{orderNumber}}  ", "  Total {{totalFormatted}} ({{statusLabel}})  ", "INACTIVE");
        assertEquals("Hello {{orderNumber}}", saved.getSubject()); assertEquals("Total {{totalFormatted}} ({{statusLabel}})", saved.getBody()); assertEquals("INACTIVE", saved.getStatus());
        assertEquals("INACTIVE", templates.findById(t.getId()).orElseThrow().getStatus());
        assertEquals("ORDER_PLACED", saved.getCode(), "code and channel cannot be changed");
        assertEquals("EMAIL", saved.getChannel());
    }

    @Test
    void unknownPlaceholdersAreRefusedInTheSubjectOrTheBody() {
        UUID id = templates.findByCodeAndChannel("ORDER_PLACED", "EMAIL").orElseThrow().getId();
        ApiException inBody = fails(() -> svc.updateTemplate(admin, id, "fine subject", "Hello {{password}}", "ACTIVE"));
        assertEquals("UNKNOWN_PLACEHOLDER", inBody.code()); assertEquals(HttpStatus.BAD_REQUEST, inBody.status()); assertTrue(inBody.getMessage().contains("{{password}}"));
        assertEquals("UNKNOWN_PLACEHOLDER", fails(() -> svc.updateTemplate(admin, id, "Hi {{userEmail}}", "fine body", "ACTIVE")).code());
        assertEquals("Order {{orderNumber}} placed", templates.findById(id).orElseThrow().getSubject(), "a refused edit changes nothing");
    }

    @Test
    void everyPlaceholderTheSeededTemplatesUseIsAllowed() {
        for (Template t : templates.findAll()) assertDoesNotThrow(() -> { svc.updateTemplate(admin, t.getId(), t.getSubject(), t.getBody(), t.getStatus()); }, t.getCode() + "/" + t.getChannel());
    }

    @Test
    void editingAnUnknownTemplateIs404() {
        ApiException e = fails(() -> svc.updateTemplate(admin, UUID.randomUUID(), "fine subject", "fine body", "ACTIVE"));
        assertEquals("TEMPLATE_NOT_FOUND", e.code()); assertEquals(HttpStatus.NOT_FOUND, e.status());
    }

    @Test
    void historyFiltersByChannelAndStatusAndNeedsTheAuditPermission() {
        UUID u = UUID.randomUUID();
        inApp(u, "USER", "UNREAD", Instant.now()); email(u, "SENT"); email(u, "FAILED"); email(u, "FAILED");
        assertEquals(4, svc.history(admin, null, null, 0, 15).total());
        assertEquals(3, svc.history(admin, "EMAIL", null, 0, 15).total());
        assertEquals(2, svc.history(admin, "EMAIL", "FAILED", 0, 15).total());
        assertEquals(1, svc.history(admin, null, "UNREAD", 0, 15).total());
        assertEquals(4, svc.history(admin, "", "", 0, 15).total(), "blank filters mean no filter");
        assertEquals(0, svc.history(admin, "IN_APP", "FAILED", 0, 15).total());
        assertEquals(100, svc.history(admin, null, null, 0, 9999).size());
        assertEquals(1, svc.history(admin, null, null, 0, 0).size());
        granted.remove("VIEW_AUDIT_LOGS");
        assertEquals("PERMISSION_DENIED", fails(() -> svc.history(admin, null, null, 0, 15)).code());
    }

    @Test
    void historyIsNewestFirst() {
        UUID u = UUID.randomUUID();
        Notification a = inApp(u, "USER", "UNREAD", Instant.now().minusSeconds(100)), b = inApp(u, "USER", "UNREAD", Instant.now().minusSeconds(10)), c = inApp(u, "USER", "UNREAD", Instant.now().minusSeconds(50));
        assertEquals(List.of(b.getId(), c.getId(), a.getId()), svc.history(admin, null, null, 0, 15).items().stream().map(Notification::getId).toList());
    }

    @Test
    void statsCountEmailsAndInboxItemsAndNeedTheAuditPermission() {
        UUID u = UUID.randomUUID();
        email(u, "SENT"); email(u, "SENT"); email(u, "FAILED"); inApp(u, "USER", "UNREAD", Instant.now()); inApp(u, "USER", "READ", Instant.now()); inApp(u, "USER", "READ", Instant.now());
        Map<String, Object> s = svc.stats(admin);
        assertEquals(2L, s.get("emailsSent")); assertEquals(1L, s.get("emailsFailed")); assertEquals(1L, s.get("inAppUnread")); assertEquals(2L, s.get("inAppRead"));
        granted.clear();
        assertEquals(HttpStatus.FORBIDDEN, fails(() -> svc.stats(admin)).status());
    }

    @Test
    void theAuthorizationCheckAsksForTheRightPermissionAsAGetRequest() {
        svc.stats(admin);
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(authz).post(eq("/api/internal/authz/check"), body.capture(), eq(NotificationService.Decision.class));
        Map<?, ?> m = (Map<?, ?>) body.getValue();
        assertEquals("VIEW_AUDIT_LOGS", m.get("permission")); assertEquals(admin.userId(), m.get("userId")); assertEquals("ADMIN", m.get("userType"));
        assertEquals(Map.of("request.method", "GET"), m.get("context"));
    }

    // ---- seeder and schema rules ----

    @Test
    void theSeederCreatesBothChannelsOnceAndNeverOverwritesEdits() {
        assertEquals(38, templates.count());
        Template t = templates.findByCodeAndChannel("LOW_STOCK", "IN_APP").orElseThrow();
        t.setSubject("Edited by an admin"); templates.save(t);
        new TemplateSeeder(templates).run(null);
        assertEquals(38, templates.count());
        assertEquals("Edited by an admin", templates.findByCodeAndChannel("LOW_STOCK", "IN_APP").orElseThrow().getSubject());
        assertEquals(UUID.nameUUIDFromBytes("LOW_STOCKIN_APP".getBytes()), t.getId(), "seeded ids are stable across environments");
    }

    @Test
    void everyTemplateTheEventRulesNeedIsSeeded() throws Exception {
        List<String> events = List.of("OrderPaid", "PaymentFailed", "OrderCancelled", "OrderProcessing", "ShipmentCreated", "ShipmentDelivered", "ReturnRequested", "ReturnApproved", "SettlementApproved", "SellerStatusChanged", "ProductSubmitted", "ProductApproved", "LowStockDetected", "RefundFailed", "RefundCompleted");
        for (String type : events) for (NotificationService.Rule r : svc.rulesFor(event(type, "{\"orderId\":\"o\",\"returnId\":\"r\",\"productId\":\"p\",\"userId\":\"u\"}")))
            assertTrue(templates.findByCodeAndChannel(r.template(), "IN_APP").isPresent(), type + " -> " + r.template());
        for (String type : List.of("OrderCreated")) for (NotificationService.Rule r : svc.rulesFor(event(type, "{\"orderId\":\"o\",\"status\":\"CONFIRMED\"}")))
            assertTrue(templates.findByCodeAndChannel(r.template(), "EMAIL").isPresent(), type + " -> " + r.template());
    }

    @Test
    void theDatabaseRefusesBrokenNotificationRows() {
        String insert = "insert into notifications (id, user_id, channel, title, body, status, template_code, audience, dedupe_key) values (gen_random_uuid(), ?, ?, 't', 'b', ?, 'X', ?, ?)";
        UUID u = UUID.randomUUID();
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, null, "IN_APP", "UNREAD", "USER", "k1"), "a personal message needs a user");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, u, "SMS", "UNREAD", "USER", "k2"), "unknown channel");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, u, "IN_APP", "ARCHIVED", "USER", "k3"), "unknown status");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, u, "IN_APP", "UNREAD", "EVERYONE", "k4"), "unknown audience");
        assertEquals(1, jdbc.update(insert, null, "IN_APP", "UNREAD", "ADMINS", "k5"), "the shared admin feed has no user");
        assertEquals(1, jdbc.update(insert, u, "IN_APP", "UNREAD", "USER", "k6"));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, u, "IN_APP", "UNREAD", "USER", "k6"), "the dedupe key is unique");
    }

    @Test
    void aTemplateCodeExistsOncePerChannelAndOnlyForKnownValues() {
        String insert = "insert into notification_templates (id, code, channel, subject, body, status) values (gen_random_uuid(), ?, ?, 'subject', 'body', ?)";
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, "ORDER_PLACED", "EMAIL", "ACTIVE"), "duplicate code and channel");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, "NEW_CODE", "PUSH", "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(insert, "NEW_CODE", "EMAIL", "DELETED"));
        assertEquals(1, jdbc.update(insert, "NEW_CODE", "EMAIL", "ACTIVE"));
        assertEquals(1, jdbc.update(insert, "NEW_CODE", "IN_APP", "ACTIVE"), "the same code is allowed on the other channel");
    }

    @Test
    void entityTimestampsAreFilledAutomatically() {
        Template t = templates.findByCodeAndChannel("ORDER_PAID", "EMAIL").orElseThrow();
        assertNotNull(t.getUpdatedAt());
        Instant before = t.getUpdatedAt();
        t.setBody("Changed body text"); templates.saveAndFlush(t);
        assertFalse(templates.findById(t.getId()).orElseThrow().getUpdatedAt().isBefore(before));
        Notification n = inApp(UUID.randomUUID(), "USER", "UNREAD", Instant.now());
        assertNotNull(notifications.findById(n.getId()).orElseThrow().getCreatedAt());
        assertTrue(notifications.existsByDedupeKey(n.getDedupeKey()));
        assertFalse(notifications.existsByDedupeKey("missing"));
    }
}
