package com.shop.shipping.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.shipping.domain.Entities.Shipment;
import com.shop.shipping.domain.repo.CarrierRepository;
import com.shop.shipping.domain.repo.ShipmentRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** Shipping labels (one active label per shipment, cancellable while the parcel has not been picked up) and carrier rate rules. */
@Service
public class LabelService {
    private final ShippingService base; private final ShipmentRepository shipments; private final CarrierRepository carriers; private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final InternalClient orders;

    public LabelService(ShippingService base, ShipmentRepository shipments, CarrierRepository carriers, JdbcTemplate jdbc, TransactionTemplate tx, @Qualifier("orderClient") InternalClient orders) {
        this.base = base; this.shipments = shipments; this.carriers = carriers; this.jdbc = jdbc; this.tx = tx; this.orders = orders;
    }

    public record LabelView(UUID id, UUID shipmentId, String labelNumber, String carrier, String status, int weightGrams, String recipientName, String addressText, String postalCode, BigDecimal codAmount, java.time.Instant generatedAt, java.time.Instant cancelledAt, String cancelReason, int downloadCount) {}
    public record Download(byte[] bytes, String filename) {}
    public record RateRule(UUID id, String carrier, String destinationState, int weightMinGrams, int weightMaxGrams, BigDecimal baseRate, String status, java.time.Instant createdAt) {}
    public record Quote(String carrier, int weightGrams, String state, BigDecimal rate, UUID ruleId) {}

    private static final org.springframework.jdbc.core.RowMapper<LabelView> LABEL = (r, i) -> new LabelView(r.getObject("id", UUID.class), r.getObject("shipment_id", UUID.class), r.getString("label_number"), r.getString("carrier"), r.getString("status"), r.getInt("weight_grams"),
            r.getString("recipient_name"), r.getString("address_text"), r.getString("postal_code"), r.getBigDecimal("cod_amount"), r.getTimestamp("generated_at").toInstant(), r.getTimestamp("cancelled_at") == null ? null : r.getTimestamp("cancelled_at").toInstant(), r.getString("cancel_reason"), r.getInt("download_count"));

    private Shipment ownShipment(AuthUser u, UUID id) { String sid = base.sellerId(u); return shipments.findById(id).filter(s -> s.getSellerId().equals(sid)).orElseThrow(() -> ApiException.notFound("SHIPMENT_NOT_FOUND", "Shipment not found")); }
    private List<LabelView> labelsOf(UUID shipmentId) { return jdbc.query("select * from shipping_labels where shipment_id = ? order by generated_at desc", LABEL, shipmentId); }

    /** Latest label first; empty when none was ever generated. */
    public List<LabelView> labels(AuthUser u, UUID shipmentId) { ownShipment(u, shipmentId); return labelsOf(shipmentId); }

    public List<LabelView> adminLabels(AuthUser u, UUID shipmentId) { base.require(u, "VIEW_ORDERS"); return labelsOf(shipmentId); }

    public LabelView generate(AuthUser u, UUID shipmentId, int weightGrams) {
        Shipment s = ownShipment(u, shipmentId);
        if (!"CREATED".equals(s.getStatus())) throw ApiException.conflict("LABEL_NOT_ALLOWED", "A label can only be generated before the parcel is picked up (shipment is " + s.getStatus().toLowerCase().replace('_', ' ') + ")");
        if (jdbc.queryForObject("select count(*) from shipping_labels where shipment_id = ? and status = 'ACTIVE'", Integer.class, shipmentId) > 0) throw ApiException.conflict("LABEL_EXISTS", "This shipment already has an active label. Cancel it to generate a new one.");
        JsonNode f = orders.get("/api/internal/orders/fulfilments/" + s.getFulfilmentId(), JsonNode.class); JsonNode a = f.get("address");
        if (a == null || a.isNull()) throw ApiException.conflict("ADDRESS_MISSING", "The delivery address of this order is not available");
        String line = a.get("line1").asText() + (a.hasNonNull("line2") ? ", " + a.get("line2").asText() : "") + ", " + a.get("city").asText() + ", " + a.get("state").asText();
        BigDecimal cod = BigDecimal.ZERO; String pay = f.hasNonNull("paymentStatus") ? f.get("paymentStatus").asText() : "";
        if ("COD_DUE".equals(pay)) cod = new BigDecimal(f.get("fulfilment").get("subtotal").asText()).add(new BigDecimal(f.get("fulfilment").get("shippingFee").asText())).setScale(2, RoundingMode.HALF_UP);
        String number = "LBL-" + s.getTrackingNumber(); String by = u.userId().toString(); UUID id = UUID.randomUUID(); BigDecimal codFinal = cod;
        try {
            tx.executeWithoutResult(st -> {
                jdbc.update("insert into shipping_labels (id, shipment_id, label_number, carrier, weight_grams, recipient_name, phone, address_text, postal_code, cod_amount, generated_by) values (?,?,?,?,?,?,?,?,?,?,?)",
                        id, shipmentId, number + "-" + (labelsOf(shipmentId).size() + 1), s.getCarrier(), weightGrams, a.get("recipientName").asText(), a.get("phone").asText(), line, a.get("postalCode").asText(), codFinal, by);
                base.outbox(shipmentId, "ShippingLabelGenerated", "{\"shipmentId\":\"" + shipmentId + "\",\"labelId\":\"" + id + "\",\"orderId\":\"" + s.getOrderId() + "\"}");
            });
        } catch (org.springframework.dao.DuplicateKeyException e) { throw ApiException.conflict("LABEL_EXISTS", "This shipment already has an active label. Cancel it to generate a new one."); }
        return labelsOf(shipmentId).get(0);
    }

    public Download download(AuthUser u, UUID shipmentId) {
        Shipment s = ownShipment(u, shipmentId);
        LabelView l = labelsOf(shipmentId).stream().filter(x -> "ACTIVE".equals(x.status())).findFirst().orElseThrow(() -> ApiException.notFound("LABEL_NOT_FOUND", "There is no active label for this shipment"));
        List<String> lines = new ArrayList<>(); for (String part : l.addressText().split(", ")) lines.add(part);
        String carrierName = carriers.findByCode(l.carrier()).map(c -> c.getName()).orElse(l.carrier());
        byte[] pdf = LabelPdf.build(carrierName.toUpperCase(), s.getTrackingNumber(), l.labelNumber(), l.recipientName(), phoneOf(l.id()), lines, l.postalCode(), l.weightGrams(),
                l.codAmount().signum() > 0 ? "COLLECT ON DELIVERY: INR " + l.codAmount().toPlainString() : null, s.getOrderNumber(), "Seller " + s.getSellerId().substring(0, Math.min(8, s.getSellerId().length())));
        jdbc.update("update shipping_labels set download_count = download_count + 1, last_downloaded_at = now() where id = ?", l.id());
        return new Download(pdf, l.labelNumber() + ".pdf");
    }
    private String phoneOf(UUID labelId) { return jdbc.queryForObject("select phone from shipping_labels where id = ?", String.class, labelId); }

    public LabelView cancel(AuthUser u, UUID shipmentId, String reason) {
        Shipment s = ownShipment(u, shipmentId);
        if (!"CREATED".equals(s.getStatus())) throw ApiException.conflict("LABEL_NOT_CANCELLABLE", "The parcel has already been picked up, so its label can no longer be cancelled");
        LabelView l = labelsOf(shipmentId).stream().filter(x -> "ACTIVE".equals(x.status())).findFirst().orElseThrow(() -> ApiException.notFound("LABEL_NOT_FOUND", "There is no active label for this shipment"));
        tx.executeWithoutResult(st -> {
            jdbc.update("update shipping_labels set status = 'CANCELLED', cancelled_at = now(), cancel_reason = ? where id = ? and status = 'ACTIVE'", reason.trim(), l.id());
            base.outbox(shipmentId, "ShippingLabelCancelled", "{\"shipmentId\":\"" + shipmentId + "\",\"labelId\":\"" + l.id() + "\"}");
        });
        return labelsOf(shipmentId).stream().filter(x -> x.id().equals(l.id())).findFirst().orElseThrow();
    }

    // ---- rate rules ----
    private static final org.springframework.jdbc.core.RowMapper<RateRule> RULE = (r, i) -> new RateRule(r.getObject("id", UUID.class), r.getString("carrier"), r.getString("destination_state"), r.getInt("weight_min_grams"), r.getInt("weight_max_grams"), r.getBigDecimal("base_rate"), r.getString("status"), r.getTimestamp("created_at").toInstant());

    public List<RateRule> rules(AuthUser u) { base.require(u, "VIEW_ORDERS"); return jdbc.query("select * from shipping_rate_rules order by carrier, destination_state nulls first, weight_min_grams", RULE); }

    public RateRule createRule(AuthUser u, String carrier, String state, int min, int max, BigDecimal rate) {
        base.requireConfig(u); String c = carrier.toUpperCase();
        if (carriers.findByCode(c).isEmpty()) throw ApiException.badRequest("CARRIER_INVALID", "Unknown carrier");
        if (max <= min) throw ApiException.badRequest("WEIGHT_RANGE", "The maximum weight must be above the minimum");
        String st = state == null || state.isBlank() ? null : state.trim();
        Integer overlap = jdbc.queryForObject("select count(*) from shipping_rate_rules where carrier = ? and status = 'ACTIVE' and coalesce(lower(destination_state),'*') = coalesce(lower(?),'*') and weight_min_grams < ? and weight_max_grams > ?", Integer.class, c, st, max, min);
        if (overlap != null && overlap > 0) throw ApiException.conflict("RULE_OVERLAP", "An active rule for this carrier and state already covers part of that weight range");
        UUID id = UUID.randomUUID(); jdbc.update("insert into shipping_rate_rules (id, carrier, destination_state, weight_min_grams, weight_max_grams, base_rate, created_by) values (?,?,?,?,?,?,?)", id, c, st, min, max, rate.setScale(2, RoundingMode.HALF_UP), u.userId().toString());
        return jdbc.queryForObject("select * from shipping_rate_rules where id = ?", RULE, id);
    }

    public RateRule setRuleStatus(AuthUser u, UUID id, String status) {
        base.requireConfig(u);
        if (jdbc.update("update shipping_rate_rules set status = ? where id = ?", status, id) == 0) throw ApiException.notFound("RULE_NOT_FOUND", "Rate rule not found");
        return jdbc.queryForObject("select * from shipping_rate_rules where id = ?", RULE, id);
    }

    /** Most specific match wins: a rule for the destination state beats an "anywhere" rule. */
    public Quote quote(String carrier, int weightGrams, String state) {
        String c = carrier.toUpperCase();
        List<RateRule> m = jdbc.query("select * from shipping_rate_rules where carrier = ? and status = 'ACTIVE' and weight_min_grams <= ? and weight_max_grams > ? and (destination_state is null or lower(destination_state) = lower(?)) order by (destination_state is null), base_rate limit 1", RULE, c, weightGrams, weightGrams, state == null ? "" : state);
        if (m.isEmpty()) throw ApiException.notFound("NO_RATE", "No rate rule covers this carrier, weight and destination");
        return new Quote(c, weightGrams, state, m.get(0).baseRate(), m.get(0).id());
    }
}
