package com.shop.pricing.service;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Tax rates by country, state and product tax class, valid for a date range. Prices already include tax, so a line's tax is
 * total x rate / (100 + rate), rounded half-up to 2 places. A state rate beats the country-wide rate; changes are kept in tax_rate_history.
 */
@Service
public class TaxService {
    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final PricingService base;
    public TaxService(JdbcTemplate jdbc, TransactionTemplate tx, PricingService base) { this.jdbc = jdbc; this.tx = tx; this.base = base; }

    public record Rate(UUID id, String country, String state, String taxClass, BigDecimal ratePercent, LocalDate validFrom, LocalDate validTo, String status, String createdBy, Instant createdAt) {}
    public record History(UUID id, String action, BigDecimal oldRate, BigDecimal newRate, String reason, String changedBy, Instant changedAt) {}
    public record Line(String taxClass, BigDecimal amount) {}
    public record Part(String taxClass, BigDecimal ratePercent, BigDecimal taxableIncludingTax, BigDecimal tax) {}
    public record Quote(String state, List<Part> parts, BigDecimal totalTax) {}

    private static final RowMapper<Rate> ROW = (r, i) -> new Rate(r.getObject("id", UUID.class), r.getString("country"), r.getString("state"), r.getString("tax_class"), r.getBigDecimal("rate_percent"), r.getDate("valid_from").toLocalDate(),
            r.getDate("valid_to") == null ? null : r.getDate("valid_to").toLocalDate(), r.getString("status"), r.getString("created_by"), r.getTimestamp("created_at").toInstant());
    private static void note(JdbcTemplate j, UUID id, String action, BigDecimal oldR, BigDecimal newR, String reason, String by) { j.update("insert into tax_rate_history (tax_rate_id, action, old_rate, new_rate, reason, changed_by) values (?,?,?,?,?,?)", id, action, oldR, newR, reason, by); }

    // ---- admin ----
    public List<Rate> list(AuthUser u, String taxClass, String state, String status) {
        base.require(u, "MANAGE_PLATFORM_CONFIG");
        return jdbc.query("select * from tax_rates where (?::text is null or tax_class = ?) and (?::text is null or lower(state) = lower(?)) and (?::text is null or status = ?) order by tax_class, state nulls first, valid_from desc",
                ROW, blank(taxClass), blank(taxClass), blank(state), blank(state), blank(status), blank(status));
    }
    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    public Rate create(AuthUser u, String country, String state, String taxClass, BigDecimal rate, LocalDate from, LocalDate to, String reason) {
        base.require(u, "MANAGE_PLATFORM_CONFIG");
        if (to != null && to.isBefore(from)) throw ApiException.badRequest("TAX_WINDOW", "The end date must not be before the start date");
        String st = blank(state), cls = taxClass.trim().toUpperCase(), c = country.trim().toUpperCase();
        Integer overlap = jdbc.queryForObject("select count(*) from tax_rates where country = ? and tax_class = ? and coalesce(lower(state),'*') = coalesce(lower(?),'*') and status = 'ACTIVE' and valid_from <= coalesce(?::date, date '9999-12-31') and coalesce(valid_to, date '9999-12-31') >= ?::date",
                Integer.class, c, cls, st, to == null ? null : java.sql.Date.valueOf(to), java.sql.Date.valueOf(from));
        if (overlap != null && overlap > 0) throw ApiException.conflict("TAX_OVERLAP", "An active rate for this country, state and class already covers part of that period. End it first (set its end date) or choose other dates.");
        UUID id = UUID.randomUUID(); BigDecimal r = rate.setScale(2, RoundingMode.HALF_UP);
        tx.executeWithoutResult(s -> { jdbc.update("insert into tax_rates (id, country, state, tax_class, rate_percent, valid_from, valid_to, created_by) values (?,?,?,?,?,?,?,?)", id, c, st, cls, r, java.sql.Date.valueOf(from), to == null ? null : java.sql.Date.valueOf(to), u.userId().toString()); note(jdbc, id, "CREATED", null, r, reason, u.userId().toString()); });
        return jdbc.queryForObject("select * from tax_rates where id = ?", ROW, id);
    }

    /** A rate is never edited in place: end it and create the new one, so past orders can always be explained. Only the end date and status can change. */
    public Rate update(AuthUser u, UUID id, LocalDate validTo, String status, String reason) {
        base.require(u, "MANAGE_PLATFORM_CONFIG");
        Rate cur = jdbc.query("select * from tax_rates where id = ?", ROW, id).stream().findFirst().orElseThrow(() -> ApiException.notFound("TAX_RATE_NOT_FOUND", "Tax rate not found"));
        if (validTo != null && validTo.isBefore(cur.validFrom())) throw ApiException.badRequest("TAX_WINDOW", "The end date must not be before the start date");
        String newStatus = status == null ? cur.status() : status; LocalDate newTo = validTo == null ? cur.validTo() : validTo;
        String action = !newStatus.equals(cur.status()) ? ("INACTIVE".equals(newStatus) ? "DEACTIVATED" : "ACTIVATED") : "UPDATED";
        tx.executeWithoutResult(s -> { jdbc.update("update tax_rates set valid_to = ?, status = ? where id = ?", newTo == null ? null : java.sql.Date.valueOf(newTo), newStatus, id); note(jdbc, id, action, cur.ratePercent(), cur.ratePercent(), reason, u.userId().toString()); });
        return jdbc.queryForObject("select * from tax_rates where id = ?", ROW, id);
    }

    public List<History> history(AuthUser u, UUID id) {
        base.require(u, "MANAGE_PLATFORM_CONFIG");
        return jdbc.query("select * from tax_rate_history where tax_rate_id = ? order by changed_at", (r, i) -> new History(r.getObject("id", UUID.class), r.getString("action"), r.getBigDecimal("old_rate"), r.getBigDecimal("new_rate"), r.getString("reason"), r.getString("changed_by"), r.getTimestamp("changed_at").toInstant()), id);
    }

    // ---- lookup (internal) ----
    /** Rate in force today for each requested class at the destination: the state rate if there is one, else the country-wide rate. Classes with no rate are left out. */
    public Map<String, BigDecimal> rates(String country, String state, Collection<String> classes) {
        Map<String, BigDecimal> out = new LinkedHashMap<>(); LocalDate d = java.time.LocalDate.now(ZoneId.of("Asia/Kolkata"));
        for (String cls : classes) {
            List<BigDecimal> m = jdbc.query("select rate_percent from tax_rates where country = ? and tax_class = ? and status = 'ACTIVE' and valid_from <= ? and (valid_to is null or valid_to >= ?) and (state is null or lower(state) = lower(?)) order by (state is null), valid_from desc limit 1",
                    (r, i) -> r.getBigDecimal(1), country == null ? "IN" : country.toUpperCase(), cls.toUpperCase(), java.sql.Date.valueOf(d), java.sql.Date.valueOf(d), state == null ? "" : state);
            if (!m.isEmpty()) out.put(cls.toUpperCase(), m.get(0));
        }
        return out;
    }

    public List<String> classes() { return jdbc.queryForList("select distinct tax_class from tax_rates where status = 'ACTIVE' order by 1", String.class); }

    /** Tax for a list of tax-inclusive amounts, grouped by class and rate. A class without a rate is a client error, never silently untaxed. */
    public Quote quote(String country, String state, List<Line> lines) {
        Set<String> classes = new LinkedHashSet<>(); lines.forEach(l -> classes.add(l.taxClass().toUpperCase()));
        Map<String, BigDecimal> rates = rates(country, state, classes);
        for (String c : classes) if (!rates.containsKey(c)) throw ApiException.badRequest("TAX_CLASS_UNKNOWN", "No tax rate is configured for class " + c);
        Map<String, BigDecimal> base = new LinkedHashMap<>(); for (Line l : lines) base.merge(l.taxClass().toUpperCase(), l.amount(), BigDecimal::add);
        List<Part> parts = new ArrayList<>(); BigDecimal total = BigDecimal.ZERO;
        for (var e : base.entrySet()) {
            BigDecimal r = rates.get(e.getKey()), tax = e.getValue().multiply(r).divide(BigDecimal.valueOf(100).add(r), 6, RoundingMode.HALF_UP).setScale(2, RoundingMode.HALF_UP);
            parts.add(new Part(e.getKey(), r, e.getValue().setScale(2, RoundingMode.HALF_UP), tax)); total = total.add(tax);
        }
        return new Quote(state, parts, total);
    }
}
