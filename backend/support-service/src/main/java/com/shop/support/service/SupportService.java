package com.shop.support.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Support tickets for customers and sellers. A requester sees only their own tickets and the public messages on them; staff (permission
 * MANAGE_RETURNS) see every ticket, internal notes, the assignment trail and the status history. Closed tickets are final.
 */
@Service
public class SupportService {
    static final List<String> STATUSES = List.of("OPEN", "IN_PROGRESS", "WAITING_CUSTOMER", "RESOLVED", "CLOSED");
    static final int MAX_OPEN_PER_USER = 10;
    private static final SecureRandom RNG = new SecureRandom();
    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final InternalClient authz; private final ObjectMapper json;

    public SupportService(JdbcTemplate jdbc, TransactionTemplate tx, @Qualifier("authzClient") InternalClient authz, ObjectMapper json) { this.jdbc = jdbc; this.tx = tx; this.authz = authz; this.json = json; }

    record Decision(boolean allowed, String reason, String policy) {}
    public record Category(String code, String name, String audience) {}
    public record Ticket(UUID id, String ticketNumber, UUID userId, String userType, String categoryCode, String subject, String status, String priority, String orderNumber, UUID assignedTo, Instant createdAt, Instant updatedAt, Instant resolvedAt) {}
    public record Message(UUID id, String authorType, UUID authorId, String body, boolean internal, Instant createdAt) {}
    public record HistoryRow(String field, String fromValue, String toValue, String actor, Instant createdAt) {}
    public record Assignment(UUID assignedTo, UUID assignedBy, String note, Instant createdAt) {}
    public record View(Ticket ticket, List<Message> messages, List<HistoryRow> history, List<Assignment> assignments) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}

    private static final RowMapper<Ticket> TICKET = (r, i) -> new Ticket(r.getObject("id", UUID.class), r.getString("ticket_number"), r.getObject("user_id", UUID.class), r.getString("user_type"), r.getString("category_code"), r.getString("subject"), r.getString("status"), r.getString("priority"),
            r.getString("order_number"), r.getObject("assigned_to", UUID.class), r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant(), r.getTimestamp("resolved_at") == null ? null : r.getTimestamp("resolved_at").toInstant());

    void requireStaff(AuthUser u) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "MANAGE_RETURNS", "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_RETURNS permission");
    }
    private void outbox(UUID id, String type, Map<String, Object> payload) {
        try { jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, type, json.writeValueAsString(payload)); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
    private void history(UUID ticket, String field, String from, String to, String actor) { jdbc.update("insert into support_ticket_history (ticket_id, field, from_value, to_value, actor) values (?,?,?,?,?)", ticket, field, from, to, actor); }
    private Ticket byId(UUID id) { return jdbc.query("select * from support_tickets where id = ?", TICKET, id).stream().findFirst().orElseThrow(() -> ApiException.notFound("TICKET_NOT_FOUND", "Ticket not found")); }
    private Ticket own(AuthUser u, UUID id) { Ticket t = byId(id); if (!t.userId().equals(u.userId())) throw ApiException.notFound("TICKET_NOT_FOUND", "Ticket not found"); return t; }   // another user's ticket looks like a missing one
    private View view(Ticket t, boolean staff) {
        List<Message> msgs = jdbc.query("select * from support_ticket_messages where ticket_id = ? " + (staff ? "" : "and internal = false ") + "order by created_at", (r, i) -> new Message(r.getObject("id", UUID.class), r.getString("author_type"), r.getObject("author_id", UUID.class), r.getString("body"), r.getBoolean("internal"), r.getTimestamp("created_at").toInstant()), t.id());
        List<HistoryRow> hist = jdbc.query("select * from support_ticket_history where ticket_id = ? order by created_at", (r, i) -> new HistoryRow(r.getString("field"), r.getString("from_value"), r.getString("to_value"), r.getString("actor"), r.getTimestamp("created_at").toInstant()), t.id());
        List<Assignment> as = staff ? jdbc.query("select * from support_ticket_assignments where ticket_id = ? order by created_at", (r, i) -> new Assignment(r.getObject("assigned_to", UUID.class), r.getObject("assigned_by", UUID.class), r.getString("note"), r.getTimestamp("created_at").toInstant()), t.id()) : List.of();
        return new View(t, msgs, hist, as);
    }

    // ---- requester (customer or seller) ----
    public List<Category> categories(AuthUser u) { return jdbc.query("select code, name, audience from ticket_categories where active and (audience = 'BOTH' or audience = ?) order by name", (r, i) -> new Category(r.getString(1), r.getString(2), r.getString(3)), u.userType()); }

    public View create(AuthUser u, String category, String subject, String message, String orderNumber) {
        if (categories(u).stream().noneMatch(c -> c.code().equals(category.toUpperCase()))) throw ApiException.badRequest("CATEGORY_INVALID", "Choose one of the listed categories");
        if (jdbc.queryForObject("select count(*) from support_tickets where user_id = ? and status not in ('RESOLVED','CLOSED')", Integer.class, u.userId()) >= MAX_OPEN_PER_USER) throw ApiException.conflict("TOO_MANY_OPEN", "You already have " + MAX_OPEN_PER_USER + " open tickets. Please wait for a reply or close one first.");
        UUID id = UUID.randomUUID(); String number = "TKT-" + LocalDate.now(ZoneId.of("Asia/Kolkata")).format(DateTimeFormatter.BASIC_ISO_DATE) + "-" + String.format("%06X", RNG.nextInt(0x1000000));
        tx.executeWithoutResult(s -> {
            jdbc.update("insert into support_tickets (id, ticket_number, user_id, user_type, category_code, subject, order_number) values (?,?,?,?,?,?,?)", id, number, u.userId(), u.userType(), category.toUpperCase(), subject.trim(), orderNumber == null || orderNumber.isBlank() ? null : orderNumber.trim());
            jdbc.update("insert into support_ticket_messages (ticket_id, author_id, author_type, body) values (?,?,?,?)", id, u.userId(), u.userType(), message.trim());
            history(id, "CREATED", null, "OPEN", u.userType().toLowerCase());
            outbox(id, "SupportTicketCreated", new LinkedHashMap<>(Map.of("ticketNumber", number, "userId", u.userId().toString(), "category", category.toUpperCase())));
        });
        return view(byId(id), false);
    }

    public PageResult<Ticket> mine(AuthUser u, String status, int page, int size) {
        int sz = Math.min(Math.max(size, 1), 50), pg = Math.max(page, 0); String st = status == null || status.isBlank() ? null : status.toUpperCase();
        long total = jdbc.queryForObject("select count(*) from support_tickets where user_id = ? and (?::text is null or status = ?)", Long.class, u.userId(), st, st);
        return new PageResult<>(jdbc.query("select * from support_tickets where user_id = ? and (?::text is null or status = ?) order by updated_at desc limit ? offset ?", TICKET, u.userId(), st, st, sz, pg * sz), pg, sz, total, (int) Math.ceil(total / (double) sz));
    }
    public View getMine(AuthUser u, UUID id) { return view(own(u, id), false); }

    public View reply(AuthUser u, UUID id, String body) {
        Ticket t = own(u, id);
        if ("CLOSED".equals(t.status())) throw ApiException.conflict("TICKET_CLOSED", "This ticket is closed. Please open a new one.");
        tx.executeWithoutResult(s -> {
            jdbc.update("insert into support_ticket_messages (ticket_id, author_id, author_type, body) values (?,?,?,?)", id, u.userId(), u.userType(), body.trim());
            String to = "OPEN".equals(t.status()) ? "OPEN" : "IN_PROGRESS";   // an answer from the requester puts a waiting, resolved or in-progress ticket back in the staff queue
            if (!to.equals(t.status())) { jdbc.update("update support_tickets set status = ?, resolved_at = null, updated_at = now() where id = ?", to, id); history(id, "STATUS", t.status(), to, u.userType().toLowerCase()); }
            else jdbc.update("update support_tickets set updated_at = now() where id = ?", id);
            outbox(id, "SupportTicketReplied", new LinkedHashMap<>(Map.of("ticketNumber", t.ticketNumber(), "by", "requester")));
        });
        return view(byId(id), false);
    }

    public View close(AuthUser u, UUID id) { Ticket t = own(u, id); setStatusInternal(t, "CLOSED", u.userType().toLowerCase()); return view(byId(id), false); }

    // ---- staff ----
    public PageResult<Ticket> staffList(AuthUser u, String status, String category, String assigned, String q, int page, int size) {
        requireStaff(u); int sz = Math.min(Math.max(size, 1), 50), pg = Math.max(page, 0);
        String st = blank(status), cat = blank(category), qq = blank(q) == null ? null : "%" + q.trim().toLowerCase() + "%";
        String who = "me".equals(assigned) ? u.userId().toString() : null; boolean none = "none".equals(assigned);
        String where = " where (?::text is null or status = ?) and (?::text is null or category_code = ?) and (?::text is null or lower(subject) like ? or lower(ticket_number) like ? or lower(coalesce(order_number,'')) like ?)" + (who != null ? " and assigned_to::text = ?" : "") + (none ? " and assigned_to is null" : "");
        List<Object> args = new ArrayList<>();
        args.add(st); args.add(st); args.add(cat); args.add(cat); args.add(qq); args.add(qq); args.add(qq); args.add(qq); if (who != null) args.add(who);
        long total = jdbc.queryForObject("select count(*) from support_tickets" + where, Long.class, args.toArray());
        List<Object> a2 = new ArrayList<>(args); a2.add(sz); a2.add(pg * sz);
        return new PageResult<>(jdbc.query("select * from support_tickets" + where + " order by case priority when 'URGENT' then 0 when 'HIGH' then 1 when 'NORMAL' then 2 else 3 end, created_at limit ? offset ?", TICKET, a2.toArray()), pg, sz, total, (int) Math.ceil(total / (double) sz));
    }
    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    public View staffGet(AuthUser u, UUID id) { requireStaff(u); return view(byId(id), true); }

    public View staffReply(AuthUser u, UUID id, String body, boolean internal) {
        requireStaff(u); Ticket t = byId(id);
        if ("CLOSED".equals(t.status())) throw ApiException.conflict("TICKET_CLOSED", "This ticket is closed");
        tx.executeWithoutResult(s -> {
            jdbc.update("insert into support_ticket_messages (ticket_id, author_id, author_type, body, internal) values (?,?, 'ADMIN', ?, ?)", id, u.userId(), body.trim(), internal);
            if (!internal) {
                if (!"WAITING_CUSTOMER".equals(t.status()) && !"RESOLVED".equals(t.status())) { jdbc.update("update support_tickets set status = 'WAITING_CUSTOMER', updated_at = now() where id = ?", id); history(id, "STATUS", t.status(), "WAITING_CUSTOMER", "admin"); }
                else jdbc.update("update support_tickets set updated_at = now() where id = ?", id);
                outbox(id, "SupportTicketReplied", new LinkedHashMap<>(Map.of("ticketNumber", t.ticketNumber(), "userId", t.userId().toString(), "by", "staff")));
            }
        });
        return view(byId(id), true);
    }

    /** Assign to a staff member (or clear). The assignment trail is kept; assigning an OPEN ticket starts work on it. */
    public View assign(AuthUser u, UUID id, UUID to, String note) {
        requireStaff(u); Ticket t = byId(id); if ("CLOSED".equals(t.status())) throw ApiException.conflict("TICKET_CLOSED", "This ticket is closed");
        tx.executeWithoutResult(s -> {
            jdbc.update("update support_tickets set assigned_to = ?, updated_at = now() where id = ?", to, id);
            jdbc.update("insert into support_ticket_assignments (ticket_id, assigned_to, assigned_by, note) values (?,?,?,?)", id, to, u.userId(), note);
            if (to != null && "OPEN".equals(t.status())) { jdbc.update("update support_tickets set status = 'IN_PROGRESS' where id = ?", id); history(id, "STATUS", "OPEN", "IN_PROGRESS", "admin"); }
        });
        return view(byId(id), true);
    }

    public View setStatus(AuthUser u, UUID id, String status) { requireStaff(u); setStatusInternal(byId(id), status, "admin"); return view(byId(id), true); }

    private void setStatusInternal(Ticket t, String to, String actor) {
        if (!STATUSES.contains(to)) throw ApiException.badRequest("STATUS_INVALID", "Unknown status");
        if ("CLOSED".equals(t.status())) throw ApiException.conflict("TICKET_CLOSED", "This ticket is closed and cannot change");
        if (t.status().equals(to)) return;
        tx.executeWithoutResult(s -> {
            jdbc.update("update support_tickets set status = ?, updated_at = now(), resolved_at = case when ? in ('RESOLVED','CLOSED') then coalesce(resolved_at, now()) else null end where id = ?", to, to, t.id());
            history(t.id(), "STATUS", t.status(), to, actor);
            outbox(t.id(), "SupportTicketStatusChanged", new LinkedHashMap<>(Map.of("ticketNumber", t.ticketNumber(), "userId", t.userId().toString(), "status", to)));
        });
    }

    public View setPriority(AuthUser u, UUID id, String priority) {
        requireStaff(u); Ticket t = byId(id);
        if (!t.priority().equals(priority)) tx.executeWithoutResult(s -> { jdbc.update("update support_tickets set priority = ?, updated_at = now() where id = ?", priority, id); history(id, "PRIORITY", t.priority(), priority, "admin"); });
        return view(byId(id), true);
    }

    public Map<String, Object> stats(AuthUser u) {
        requireStaff(u);
        Map<String, Long> by = new LinkedHashMap<>(); STATUSES.forEach(x -> by.put(x.toLowerCase(), 0L)); jdbc.queryForList("select status, count(*) c from support_tickets group by status").forEach(r -> by.put(((String) r.get("status")).toLowerCase(), ((Number) r.get("c")).longValue()));
        return Map.of("byStatus", by, "unassigned", jdbc.queryForObject("select count(*) from support_tickets where assigned_to is null and status in ('OPEN','IN_PROGRESS')", Long.class),
                "urgent", jdbc.queryForObject("select count(*) from support_tickets where priority = 'URGENT' and status not in ('RESOLVED','CLOSED')", Long.class),
                "avgFirstResolutionHours", jdbc.queryForObject("select coalesce(round(avg(extract(epoch from (resolved_at - created_at)) / 3600)::numeric, 1), 0) from support_tickets where resolved_at is not null", java.math.BigDecimal.class));
    }
    public List<Category> allCategories(AuthUser u) { requireStaff(u); return jdbc.query("select code, name, audience from ticket_categories where active order by name", (r, i) -> new Category(r.getString(1), r.getString(2), r.getString(3))); }
}
