package com.shop.shipping.delivery.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.common.event.EventConsumerRunner;
import com.shop.common.event.EventEnvelope;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * Listens to order-service's existing events on shop.events: OrderCreated binds the checkout snapshot to the order id (CONFIRMED),
 * OrderCancelled marks it CANCELLED. At-least-once delivery is de-duplicated through processed_events in the same transaction.
 */
@Component
public class DeliveryEventConsumer {
    private static final Logger log = LoggerFactory.getLogger(DeliveryEventConsumer.class);
    private final DeliverySnapshotService snapshots; private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final ObjectMapper json; private final String bootstrap;
    private EventConsumerRunner consumer;

    public DeliveryEventConsumer(DeliverySnapshotService snapshots, JdbcTemplate jdbc, TransactionTemplate tx, ObjectMapper json, @Value("${KAFKA_BOOTSTRAP:}") String bootstrap) {
        this.snapshots = snapshots; this.jdbc = jdbc; this.tx = tx; this.json = json; this.bootstrap = bootstrap;
    }

    @PostConstruct void start() { consumer = new EventConsumerRunner(bootstrap, "shipping-service-delivery", json, this::handle).start(); }
    @PreDestroy void stop() { if (consumer != null) consumer.close(); }

    public void handle(EventEnvelope e) {
        if (!"order-service".equals(e.source()) || !("OrderCreated".equals(e.type()) || "OrderCancelled".equals(e.type()))) return;
        String orderNumber = e.data().path("orderNumber").asText("");
        if (orderNumber.isBlank()) { log.warn("event.skipped id={} type={} reason=no orderNumber", e.eventId(), e.type()); return; }
        tx.executeWithoutResult(st -> {
            if (jdbc.update("insert into processed_events (event_id, event_type) values (?, ?) on conflict do nothing", e.eventId(), e.type()) == 0) return;   // replay
            if ("OrderCreated".equals(e.type())) snapshots.confirm(orderNumber, UUID.fromString(e.data().path("orderId").asText(e.aggregateId())));
            else snapshots.cancel(orderNumber);
        });
    }
}
