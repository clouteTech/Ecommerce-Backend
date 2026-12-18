package com.shop.returns.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.returns.domain.Entities.Ret;
import com.shop.returns.domain.repo.ReturnRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Reverse pickup of returned goods. Only an APPROVED return can have a pickup; at most one pickup is open (scheduled or picked up) at a time;
 * after three failed pickups the customer must hand the parcel over another way. "Received" is recorded by the existing receive step.
 */
@Service
public class PickupService {
    static final List<String> SLOTS = List.of("09:00-12:00", "12:00-15:00", "15:00-18:00");
    static final int MAX_DAYS_AHEAD = 7, MAX_FAILED = 3;
    private static final SecureRandom RNG = new SecureRandom();

    private final ReturnService base; private final ReturnRepository returns; private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final InternalClient orders; private final ObjectMapper json;

    public PickupService(ReturnService base, ReturnRepository returns, JdbcTemplate jdbc, TransactionTemplate tx, @Qualifier("orderClient") InternalClient orders, ObjectMapper json) {
        this.base = base; this.returns = returns; this.jdbc = jdbc; this.tx = tx; this.orders = orders; this.json = json;
    }

    public record Event(UUID id, String status, String note, String actor, Instant createdAt) {}
    public record Pickup(UUID id, UUID returnId, String pickupRef, String status, LocalDate pickupDate, String timeSlot, String recipientName, String phone, String addressText, String postalCode, String note, Instant createdAt, Instant updatedAt, List<Event> events) {}

    private static final RowMapper<Pickup> ROW = (r, i) -> new Pickup(r.getObject("id", UUID.class), r.getObject("return_id", UUID.class), r.getString("pickup_ref"), r.getString("status"), r.getDate("pickup_date").toLocalDate(), r.getString("time_slot"),
            r.getString("recipient_name"), r.getString("phone"), r.getString("address_text"), r.getString("postal_code"), r.getString("note"), r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant(), List.of());

    private List<Pickup> pickupsOf(UUID returnId) {
        List<Pickup> list = jdbc.query("select * from return_pickups where return_id = ? order by created_at desc", ROW, returnId); List<Pickup> out = new ArrayList<>();
        for (Pickup p : list) {
            List<Event> ev = jdbc.query("select * from return_pickup_events where pickup_id = ? order by created_at", (r, i) -> new Event(r.getObject("id", UUID.class), r.getString("status"), r.getString("note"), r.getString("actor"), r.getTimestamp("created_at").toInstant()), p.id());
            out.add(new Pickup(p.id(), p.returnId(), p.pickupRef(), p.status(), p.pickupDate(), p.timeSlot(), p.recipientName(), p.phone(), p.addressText(), p.postalCode(), p.note(), p.createdAt(), p.updatedAt(), ev));
        }
        return out;
    }

    private Ret mine(AuthUser u, UUID id) { base.require(u, "REQUEST_RETURN"); return returns.findByIdAndUserId(id, u.userId()).orElseThrow(() -> ApiException.notFound("RETURN_NOT_FOUND", "Return not found")); }

    private void event(UUID pickupId, String status, String note, String actor) { jdbc.update("insert into return_pickup_events (id, pickup_id, status, note, actor) values (?,?,?,?,?)", UUID.randomUUID(), pickupId, status, note, actor); }

    private void publish(Ret r, UUID pickupId, String type) {
        try { Map<String, Object> m = new LinkedHashMap<>(); m.put("returnId", r.getId()); m.put("pickupId", pickupId); m.put("orderId", r.getOrderId()); m.put("userId", r.getUserId()); m.put("sellerId", r.getSellerId()); m.put("orderNumber", r.getOrderNumber()); base.outbox(pickupId, type, json.writeValueAsString(m)); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    private static void checkSlot(LocalDate date, String slot) {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        if (date == null || date.isBefore(today)) throw ApiException.badRequest("PICKUP_DATE_PAST", "Choose today or a later date");
        if (date.isAfter(today.plusDays(MAX_DAYS_AHEAD))) throw ApiException.badRequest("PICKUP_DATE_FAR", "Pickups can be booked at most " + MAX_DAYS_AHEAD + " days ahead");
        if (!SLOTS.contains(slot)) throw ApiException.badRequest("PICKUP_SLOT", "Choose one of: " + String.join(", ", SLOTS));
    }

    // ---- customer ----
    public List<Pickup> customerList(AuthUser u, UUID returnId) { mine(u, returnId); return pickupsOf(returnId); }

    public Pickup schedule(AuthUser u, UUID returnId, LocalDate date, String slot) {
        Ret r = mine(u, returnId);
        if (!"APPROVED".equals(r.getStatus())) throw ApiException.conflict("PICKUP_NOT_ALLOWED", "A pickup can be booked once the seller has approved the return (it is " + r.getStatus().toLowerCase().replace('_', ' ') + ")");
        checkSlot(date, slot);
        long failed = jdbc.queryForObject("select count(*) from return_pickups where return_id = ? and status = 'FAILED'", Long.class, returnId);
        if (failed >= MAX_FAILED) throw ApiException.conflict("PICKUP_LIMIT", "Pickup failed " + MAX_FAILED + " times. Please contact the seller to arrange another way to return the items.");
        if (jdbc.queryForObject("select count(*) from return_pickups where return_id = ? and status in ('SCHEDULED','PICKED_UP')", Long.class, returnId) > 0) throw ApiException.conflict("PICKUP_EXISTS", "A pickup is already booked for this return. Reschedule or cancel it instead.");
        JsonNode a = orders.get("/api/internal/orders/" + r.getOrderId(), JsonNode.class).get("address");
        if (a == null || a.isNull()) throw ApiException.conflict("ADDRESS_MISSING", "The pickup address is not available");
        String line = a.get("line1").asText() + (a.hasNonNull("line2") ? ", " + a.get("line2").asText() : "") + ", " + a.get("city").asText() + ", " + a.get("state").asText();
        UUID id = UUID.randomUUID(); String ref = "RPK" + String.format("%010d", Math.abs(RNG.nextLong() % 10_000_000_000L));
        try {
            tx.executeWithoutResult(st -> {
                jdbc.update("insert into return_pickups (id, return_id, pickup_ref, pickup_date, time_slot, recipient_name, phone, address_text, postal_code) values (?,?,?,?,?,?,?,?,?)", id, returnId, ref, java.sql.Date.valueOf(date), slot, a.get("recipientName").asText(), a.get("phone").asText(), line, a.get("postalCode").asText());
                event(id, "SCHEDULED", "Pickup booked for " + date + " " + slot, "customer"); publish(r, id, "ReturnPickupScheduled");
            });
        } catch (DuplicateKeyException e) { throw ApiException.conflict("PICKUP_EXISTS", "A pickup is already booked for this return. Reschedule or cancel it instead."); }
        return pickupsOf(returnId).get(0);
    }

    public Pickup reschedule(AuthUser u, UUID returnId, LocalDate date, String slot) {
        Ret r = mine(u, returnId); checkSlot(date, slot);
        Pickup open = pickupsOf(returnId).stream().filter(p -> "SCHEDULED".equals(p.status())).findFirst().orElseThrow(() -> ApiException.conflict("NO_SCHEDULED_PICKUP", "There is no scheduled pickup to change (a parcel that was already collected cannot be rescheduled)"));
        tx.executeWithoutResult(st -> {
            jdbc.update("update return_pickups set pickup_date = ?, time_slot = ?, updated_at = now() where id = ? and status = 'SCHEDULED'", java.sql.Date.valueOf(date), slot, open.id());
            event(open.id(), "SCHEDULED", "Rescheduled to " + date + " " + slot, "customer"); publish(r, open.id(), "ReturnPickupScheduled");
        });
        return pickupsOf(returnId).get(0);
    }

    public Pickup cancel(AuthUser u, UUID returnId) {
        Ret r = mine(u, returnId);
        Pickup open = pickupsOf(returnId).stream().filter(p -> "SCHEDULED".equals(p.status())).findFirst().orElseThrow(() -> ApiException.conflict("NO_SCHEDULED_PICKUP", "There is no scheduled pickup to cancel"));
        tx.executeWithoutResult(st -> { jdbc.update("update return_pickups set status = 'CANCELLED', updated_at = now() where id = ? and status = 'SCHEDULED'", open.id()); event(open.id(), "CANCELLED", "Cancelled by the customer", "customer"); publish(r, open.id(), "ReturnPickupCancelled"); });
        return pickupsOf(returnId).get(0);
    }

    // ---- seller / admin ----
    public List<Pickup> staffList(AuthUser u, UUID returnId) { base.loadFor(u, returnId); return pickupsOf(returnId); }

    /** The courier collected the parcel (SCHEDULED -> PICKED_UP) or could not (SCHEDULED -> FAILED). */
    public Pickup update(AuthUser u, UUID returnId, String status, String note) {
        Ret r = base.loadFor(u, returnId);
        Pickup p = pickupsOf(returnId).stream().filter(x -> "SCHEDULED".equals(x.status())).findFirst().orElseThrow(() -> ApiException.conflict("NO_SCHEDULED_PICKUP", "There is no scheduled pickup for this return"));
        if ("FAILED".equals(status) && (note == null || note.trim().length() < 3)) throw ApiException.badRequest("NOTE_REQUIRED", "Say why the pickup failed");
        String text = note == null || note.isBlank() ? ("PICKED_UP".equals(status) ? "Parcel collected" : "Pickup failed") : note.trim();
        tx.executeWithoutResult(st -> {
            jdbc.update("update return_pickups set status = ?, note = ?, updated_at = now() where id = ? and status = 'SCHEDULED'", status, text.length() > 200 ? text.substring(0, 200) : text, p.id());
            event(p.id(), status, text.length() > 200 ? text.substring(0, 200) : text, base.actor(u)); publish(r, p.id(), "PICKED_UP".equals(status) ? "ReturnPickupPickedUp" : "ReturnPickupFailed");
        });
        return pickupsOf(returnId).get(0);
    }
}
