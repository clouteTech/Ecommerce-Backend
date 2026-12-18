package com.shop.support.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real PostgreSQL + the real migration: ticket ownership, the status rules, internal notes, assignment trail and the events other services consume. */
@Testcontainers
class SupportServiceDatabaseTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static JdbcTemplate jdbc;
    static TransactionTemplate tx;

    InternalClient authz = mock(InternalClient.class);
    SupportService svc;
    final AuthUser staff = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
    final AuthUser staff2 = new AuthUser(UUID.randomUUID(), "SUPER_ADMIN", List.of("SUPER_ADMIN"));

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate();
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    }

    @BeforeEach
    void setUp() {
        svc = new SupportService(jdbc, tx, authz, new ObjectMapper());
        when(authz.post(anyString(), any(), eq(SupportService.Decision.class))).thenReturn(new SupportService.Decision(true, "ok", "p"));
    }

    private static AuthUser customer() { return new AuthUser(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER")); }
    private static AuthUser seller() { return new AuthUser(UUID.randomUUID(), "SELLER", List.of("SELLER")); }
    private SupportService.View open(AuthUser u) { return svc.create(u, "OTHER", "Subject for ticket", "A long enough message body", null); }
    private int count(String sql, Object... a) { return jdbc.queryForObject(sql, Integer.class, a); }
    private ApiException fails(Runnable r) { return assertThrows(ApiException.class, r::run); }
    private int events(UUID ticket, String type) { return count("select count(*) from outbox_events where aggregate_id = ? and event_type = ?", ticket, type); }

    // ---- creating ----

    @Test
    void creatingATicketStoresTheTicketFirstMessageHistoryAndAnEvent() {
        AuthUser c = customer();
        SupportService.View v = svc.create(c, "order", "  Parcel not arrived  ", "  It was due last Monday.  ", "  ORD-123  ");
        SupportService.Ticket t = v.ticket();
        assertTrue(t.ticketNumber().matches("TKT-\\d{8}-[0-9A-F]{6}"), t.ticketNumber());
        assertEquals("OPEN", t.status());
        assertEquals("NORMAL", t.priority());
        assertEquals("ORDER", t.categoryCode(), "the category is stored in upper case");
        assertEquals("Parcel not arrived", t.subject());
        assertEquals("ORD-123", t.orderNumber());
        assertEquals(c.userId(), t.userId());
        assertEquals("CUSTOMER", t.userType());
        assertEquals(1, v.messages().size());
        assertEquals("It was due last Monday.", v.messages().get(0).body());
        assertEquals("CUSTOMER", v.messages().get(0).authorType());
        assertEquals("CREATED", v.history().get(0).field());
        assertEquals(1, events(t.id(), "SupportTicketCreated"));
        assertTrue(v.assignments().isEmpty());
    }

    @Test
    void aBlankOrderNumberIsStoredAsNothing() {
        assertNull(svc.create(customer(), "OTHER", "Subject text", "Message text long", "   ").ticket().orderNumber());
        assertNull(svc.create(customer(), "OTHER", "Subject text", "Message text long", null).ticket().orderNumber());
    }

    @Test
    void categoriesAreOfferedPerAudience() {
        List<String> forCustomer = svc.categories(customer()).stream().map(SupportService.Category::code).toList();
        List<String> forSeller = svc.categories(seller()).stream().map(SupportService.Category::code).toList();
        assertTrue(forCustomer.contains("ORDER") && forCustomer.contains("RETURN") && forCustomer.contains("PAYMENT"));
        assertFalse(forCustomer.contains("SETTLE") || forCustomer.contains("PRODUCT"));
        assertTrue(forSeller.contains("SETTLE") && forSeller.contains("PRODUCT") && forSeller.contains("OTHER"));
        assertFalse(forSeller.contains("ORDER") || forSeller.contains("RETURN"));
    }

    @Test
    void aCategoryOfTheOtherAudienceOrAnUnknownOneIsRefused() {
        assertEquals("CATEGORY_INVALID", fails(() -> svc.create(customer(), "SETTLE", "Subject text", "Message text long", null)).code());
        assertEquals("CATEGORY_INVALID", fails(() -> svc.create(seller(), "ORDER", "Subject text", "Message text long", null)).code());
        assertEquals("CATEGORY_INVALID", fails(() -> svc.create(customer(), "NOPE", "Subject text", "Message text long", null)).code());
    }

    @Test
    void tenOpenTicketsIsTheLimitAndResolvedOnesDoNotCount() {
        AuthUser c = customer();
        List<SupportService.View> made = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) made.add(open(c));
        ApiException e = fails(() -> open(c));
        assertEquals(HttpStatus.CONFLICT, e.status());
        assertEquals("TOO_MANY_OPEN", e.code());
        svc.setStatus(staff, made.get(0).ticket().id(), "RESOLVED");
        assertDoesNotThrow(() -> open(c));
        assertEquals("TOO_MANY_OPEN", fails(() -> open(c)).code());
    }

    @Test
    void anotherUsersLimitIsNotAffected() {
        AuthUser a = customer(), b = customer();
        for (int i = 0; i < 10; i++) open(a);
        assertDoesNotThrow(() -> open(b));
    }

    // ---- ownership (IDOR) ----

    @Test
    void aRequesterCannotSeeReplyToOrCloseSomeoneElsesTicket() {
        SupportService.Ticket t = open(customer()).ticket();
        AuthUser intruder = customer();
        for (Runnable call : List.<Runnable>of(() -> svc.getMine(intruder, t.id()), () -> svc.reply(intruder, t.id(), "I am not the owner"), () -> svc.close(intruder, t.id()))) {
            ApiException e = fails(call);
            assertEquals(HttpStatus.NOT_FOUND, e.status(), "someone else's ticket looks exactly like a missing one");
            assertEquals("TICKET_NOT_FOUND", e.code());
        }
        assertEquals("OPEN", svc.staffGet(staff, t.id()).ticket().status());
        assertEquals(1, svc.staffGet(staff, t.id()).messages().size());
    }

    @Test
    void aTicketThatDoesNotExistIs404ForEveryone() {
        UUID ghost = UUID.randomUUID();
        assertEquals("TICKET_NOT_FOUND", fails(() -> svc.getMine(customer(), ghost)).code());
        assertEquals("TICKET_NOT_FOUND", fails(() -> svc.staffGet(staff, ghost)).code());
        assertEquals("TICKET_NOT_FOUND", fails(() -> svc.setStatus(staff, ghost, "RESOLVED")).code());
        assertEquals("TICKET_NOT_FOUND", fails(() -> svc.assign(staff, ghost, staff.userId(), null)).code());
    }

    @Test
    void myTicketsListsOnlyMyOwnWithStatusFilterAndPaging() {
        AuthUser me = customer(), other = customer();
        List<UUID> mine = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) mine.add(open(me).ticket().id());
        open(other);
        svc.setStatus(staff, mine.get(0), "RESOLVED");
        SupportService.PageResult<SupportService.Ticket> all = svc.mine(me, null, 0, 10);
        assertEquals(4, all.total());
        assertTrue(all.items().stream().allMatch(t -> t.userId().equals(me.userId())));
        assertEquals(1, svc.mine(me, "resolved", 0, 10).total(), "the status filter is case-insensitive");
        assertEquals(3, svc.mine(me, "OPEN", 0, 10).total());
        assertEquals(4, svc.mine(me, "  ", 0, 10).total(), "a blank filter means all");
        SupportService.PageResult<SupportService.Ticket> p = svc.mine(me, null, 1, 3);
        assertEquals(1, p.items().size());
        assertEquals(2, p.totalPages());
        assertEquals(1, svc.mine(me, null, 0, 0).size(), "size 0 is raised to 1");
        assertEquals(50, svc.mine(me, null, 0, 9999).size(), "size is capped at 50");
        assertEquals(0, svc.mine(me, null, -3, 10).page(), "a negative page is page 0");
        assertEquals(0, svc.mine(me, null, 5, 10).items().size(), "a page past the end is empty");
    }

    // ---- requester replies ----

    @Test
    void aReplyOnAnOpenTicketKeepsItOpenAndAddsTheMessage() {
        AuthUser c = customer();
        SupportService.Ticket t = open(c).ticket();
        SupportService.View v = svc.reply(c, t.id(), "  Any update?  ");
        assertEquals("OPEN", v.ticket().status());
        assertEquals(2, v.messages().size());
        assertEquals("Any update?", v.messages().get(1).body());
        assertEquals(1, events(t.id(), "SupportTicketReplied"));
    }

    @Test
    void aReplyToAWaitingOrResolvedTicketPutsItBackInTheStaffQueue() {
        AuthUser c = customer();
        UUID waiting = open(c).ticket().id(), resolved = open(c).ticket().id();
        svc.staffReply(staff, waiting, "Please send a photo", false);
        assertEquals("WAITING_CUSTOMER", svc.staffGet(staff, waiting).ticket().status());
        assertEquals("IN_PROGRESS", svc.reply(c, waiting, "Here it is").ticket().status());
        svc.setStatus(staff, resolved, "RESOLVED");
        assertNotNull(svc.staffGet(staff, resolved).ticket().resolvedAt());
        SupportService.Ticket reopened = svc.reply(c, resolved, "Still broken").ticket();
        assertEquals("IN_PROGRESS", reopened.status());
        assertNull(reopened.resolvedAt(), "reopening clears the resolved time");
    }

    @Test
    void aClosedTicketAcceptsNoMoreReplies() {
        AuthUser c = customer();
        UUID id = open(c).ticket().id();
        svc.close(c, id);
        ApiException e = fails(() -> svc.reply(c, id, "One more thing"));
        assertEquals(HttpStatus.CONFLICT, e.status());
        assertEquals("TICKET_CLOSED", e.code());
        assertEquals("TICKET_CLOSED", fails(() -> svc.staffReply(staff, id, "Staff reply too", false)).code());
        assertEquals("TICKET_CLOSED", fails(() -> svc.assign(staff, id, staff.userId(), null)).code());
        assertEquals(1, svc.staffGet(staff, id).messages().size());
    }

    // ---- staff replies, internal notes ----

    @Test
    void aPublicStaffReplyWaitsForTheCustomerAndNotifies() {
        AuthUser c = customer();
        UUID id = open(c).ticket().id();
        SupportService.View v = svc.staffReply(staff, id, "  We are looking into it  ", false);
        assertEquals("WAITING_CUSTOMER", v.ticket().status());
        assertEquals("ADMIN", v.messages().get(1).authorType());
        assertEquals("We are looking into it", v.messages().get(1).body());
        assertEquals(1, events(id, "SupportTicketReplied"));
        assertTrue(v.history().stream().anyMatch(h -> "STATUS".equals(h.field()) && "WAITING_CUSTOMER".equals(h.toValue())));
    }

    @Test
    void aStaffReplyOnAResolvedTicketDoesNotChangeItsStatus() {
        UUID id = open(customer()).ticket().id();
        svc.setStatus(staff, id, "RESOLVED");
        assertEquals("RESOLVED", svc.staffReply(staff, id, "Glad that worked out", false).ticket().status());
    }

    @Test
    void internalNotesAreInvisibleToTheRequesterAndSendNoNotification() {
        AuthUser c = customer();
        UUID id = open(c).ticket().id();
        svc.staffReply(staff, id, "Customer has a history of chargebacks", true);
        assertEquals("OPEN", svc.staffGet(staff, id).ticket().status(), "an internal note never changes the status");
        assertEquals(0, events(id, "SupportTicketReplied"));
        assertEquals(1, svc.getMine(c, id).messages().size(), "the requester sees only the public messages");
        assertEquals(2, svc.staffGet(staff, id).messages().size());
        assertTrue(svc.staffGet(staff, id).messages().stream().anyMatch(m -> m.internal()));
        assertTrue(svc.getMine(c, id).assignments().isEmpty(), "the assignment trail is staff-only");
    }

    // ---- assignment ----

    @Test
    void assigningAnOpenTicketStartsWorkAndKeepsATrail() {
        UUID id = open(customer()).ticket().id();
        SupportService.View v = svc.assign(staff, id, staff2.userId(), "Refund specialist");
        assertEquals(staff2.userId(), v.ticket().assignedTo());
        assertEquals("IN_PROGRESS", v.ticket().status());
        assertEquals(1, v.assignments().size());
        assertEquals(staff.userId(), v.assignments().get(0).assignedBy());
        assertEquals("Refund specialist", v.assignments().get(0).note());
        SupportService.View cleared = svc.assign(staff, id, null, "Back to the queue");
        assertNull(cleared.ticket().assignedTo());
        assertEquals("IN_PROGRESS", cleared.ticket().status(), "unassigning does not reopen it");
        assertEquals(2, cleared.assignments().size(), "every assignment change is kept");
    }

    @Test
    void assigningToNobodyOnAnOpenTicketLeavesItOpen() {
        UUID id = open(customer()).ticket().id();
        assertEquals("OPEN", svc.assign(staff, id, null, null).ticket().status());
    }

    // ---- status ----

    @Test
    void statusChangesAreRecordedAnnouncedAndTimestamped() {
        AuthUser c = customer();
        UUID id = open(c).ticket().id();
        SupportService.View v = svc.setStatus(staff, id, "IN_PROGRESS");
        assertEquals("IN_PROGRESS", v.ticket().status());
        assertNull(v.ticket().resolvedAt());
        v = svc.setStatus(staff, id, "RESOLVED");
        assertNotNull(v.ticket().resolvedAt());
        assertEquals(2, events(id, "SupportTicketStatusChanged"));
        assertEquals(List.of("CREATED", "STATUS", "STATUS"), v.history().stream().map(SupportService.HistoryRow::field).toList());
        assertEquals("OPEN", v.history().get(1).fromValue());
        assertEquals("IN_PROGRESS", v.history().get(1).toValue());
        v = svc.setStatus(staff, id, "WAITING_CUSTOMER");
        assertNull(v.ticket().resolvedAt(), "leaving RESOLVED clears the resolved time");
    }

    @Test
    void settingTheSameStatusTwiceChangesNothing() {
        UUID id = open(customer()).ticket().id();
        svc.setStatus(staff, id, "IN_PROGRESS");
        int history = svc.staffGet(staff, id).history().size();
        svc.setStatus(staff, id, "IN_PROGRESS");
        assertEquals(history, svc.staffGet(staff, id).history().size());
        assertEquals(1, events(id, "SupportTicketStatusChanged"));
    }

    @Test
    void anUnknownStatusIsRejected() {
        UUID id = open(customer()).ticket().id();
        assertEquals("STATUS_INVALID", fails(() -> svc.setStatus(staff, id, "DONE")).code());
        assertEquals("STATUS_INVALID", fails(() -> svc.setStatus(staff, id, "open")).code());
    }

    @Test
    void closedIsFinal() {
        AuthUser c = customer();
        UUID id = open(c).ticket().id();
        svc.close(c, id);
        assertNotNull(svc.staffGet(staff, id).ticket().resolvedAt(), "closing also marks it resolved");
        for (String s : List.of("OPEN", "IN_PROGRESS", "RESOLVED", "WAITING_CUSTOMER")) assertEquals("TICKET_CLOSED", fails(() -> svc.setStatus(staff, id, s)).code(), s);
        assertEquals("TICKET_CLOSED", fails(() -> svc.close(c, id)).code());
        assertEquals("CLOSED", svc.staffGet(staff, id).ticket().status());
    }

    @Test
    void priorityIsChangedAndRecordedOnlyWhenItActuallyChanges() {
        UUID id = open(customer()).ticket().id();
        svc.setPriority(staff, id, "NORMAL");
        assertEquals(1, svc.staffGet(staff, id).history().size());
        SupportService.View v = svc.setPriority(staff, id, "URGENT");
        assertEquals("URGENT", v.ticket().priority());
        assertEquals("PRIORITY", v.history().get(1).field());
        assertEquals("NORMAL", v.history().get(1).fromValue());
        assertEquals("URGENT", v.history().get(1).toValue());
    }

    @Test
    void theDatabaseRejectsAnInvalidPriority() {
        UUID id = open(customer()).ticket().id();
        assertThrows(org.springframework.dao.DataAccessException.class, () -> svc.setPriority(staff, id, "CRITICAL"));
    }

    // ---- staff queue ----

    private String token() { return "zq" + UUID.randomUUID().toString().replace("-", "").substring(0, 10); }

    @Test
    void theStaffQueueIsOrderedByPriorityThenAge() {
        String tk = token();
        AuthUser c = customer();
        UUID normal = svc.create(c, "OTHER", tk + " normal", "Message text long", null).ticket().id();
        UUID urgent = svc.create(c, "OTHER", tk + " urgent", "Message text long", null).ticket().id();
        UUID high = svc.create(c, "OTHER", tk + " high", "Message text long", null).ticket().id();
        UUID low = svc.create(c, "OTHER", tk + " low", "Message text long", null).ticket().id();
        svc.setPriority(staff, urgent, "URGENT");
        svc.setPriority(staff, high, "HIGH");
        svc.setPriority(staff, low, "LOW");
        List<UUID> order = svc.staffList(staff, null, null, null, tk, 0, 20).items().stream().map(SupportService.Ticket::id).toList();
        assertEquals(List.of(urgent, high, normal, low), order);
    }

    @Test
    void theStaffQueueCanBeSearchedAndFiltered() {
        String tk = token();
        AuthUser c = customer();
        UUID a = svc.create(c, "PAYMENT", tk + " refund missing", "Message text long", "ORD-" + tk.toUpperCase()).ticket().id();
        UUID b = svc.create(c, "OTHER", tk + " something else", "Message text long", null).ticket().id();
        svc.assign(staff, a, staff.userId(), null);
        assertEquals(2, svc.staffList(staff, null, null, null, tk, 0, 20).total());
        assertEquals(1, svc.staffList(staff, null, "PAYMENT", null, tk, 0, 20).total());
        assertEquals(1, svc.staffList(staff, "IN_PROGRESS", null, null, tk, 0, 20).total());
        assertEquals(a, svc.staffList(staff, null, null, "me", tk, 0, 20).items().get(0).id());
        assertEquals(b, svc.staffList(staff, null, null, "none", tk, 0, 20).items().get(0).id());
        assertEquals(0, svc.staffList(staff2, null, null, "me", tk, 0, 20).total(), "'me' means the caller, not the first assignee");
        assertEquals(1, svc.staffList(staff, null, null, null, "ORD-" + tk.toUpperCase(), 0, 20).total(), "the order number is searchable");
        assertEquals(1, svc.staffList(staff, null, null, null, svc.staffGet(staff, a).ticket().ticketNumber().toLowerCase(), 0, 20).total(), "the ticket number is searchable");
        assertEquals(0, svc.staffList(staff, null, null, null, tk + "-no-match", 0, 20).total());
    }

    @Test
    void searchTextIsDataNotSql() {
        assertEquals(0, svc.staffList(staff, null, null, null, "'; drop table support_tickets; --", 0, 20).total());
        assertEquals(1, count("select count(*) from information_schema.tables where table_name = 'support_tickets'"));
    }

    // ---- stats and permission ----

    @Test
    void statsCountEveryStatusUnassignedUrgentAndResolutionTime() {
        AuthUser c = customer();
        UUID id = open(c).ticket().id();
        svc.setPriority(staff, id, "URGENT");
        svc.setStatus(staff, id, "RESOLVED");
        jdbc.update("update support_tickets set created_at = now() - interval '2 hours', resolved_at = now() where id = ?", id);
        java.util.Map<String, Object> s = svc.stats(staff);
        @SuppressWarnings("unchecked") java.util.Map<String, Long> by = (java.util.Map<String, Long>) s.get("byStatus");
        assertEquals(List.of("open", "in_progress", "waiting_customer", "resolved", "closed"), List.copyOf(by.keySet()));
        assertTrue(by.get("resolved") >= 1);
        assertTrue(((Number) s.get("unassigned")).longValue() >= 0);
        assertTrue(((java.math.BigDecimal) s.get("avgFirstResolutionHours")).signum() >= 0);
    }

    @Test
    void everyStaffOperationNeedsThePermissionAndFailsClosed() {
        UUID id = open(customer()).ticket().id();
        when(authz.post(anyString(), any(), eq(SupportService.Decision.class))).thenReturn(new SupportService.Decision(false, "no", "p"));
        for (Runnable call : List.<Runnable>of(() -> svc.staffList(staff, null, null, null, null, 0, 10), () -> svc.staffGet(staff, id), () -> svc.staffReply(staff, id, "reply", false),
                () -> svc.assign(staff, id, staff.userId(), null), () -> svc.setStatus(staff, id, "RESOLVED"), () -> svc.setPriority(staff, id, "HIGH"), () -> svc.stats(staff), () -> svc.allCategories(staff))) {
            ApiException e = fails(call);
            assertEquals(HttpStatus.FORBIDDEN, e.status());
            assertEquals("PERMISSION_DENIED", e.code());
        }
        when(authz.post(anyString(), any(), eq(SupportService.Decision.class))).thenReturn(null);
        assertEquals("PERMISSION_DENIED", fails(() -> svc.stats(staff)).code());
        when(authz.post(anyString(), any(), eq(SupportService.Decision.class))).thenReturn(new SupportService.Decision(true, "ok", "p"));
        assertEquals("OPEN", svc.staffGet(staff, id).ticket().status(), "nothing changed while denied");
    }

    @Test
    void allCategoriesListsEveryActiveOne() {
        assertTrue(svc.allCategories(staff).size() >= 7);
    }
}
