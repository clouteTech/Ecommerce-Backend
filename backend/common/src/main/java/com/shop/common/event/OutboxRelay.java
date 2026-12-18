package com.shop.common.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Transactional-outbox relay. Services write an outbox_events row in the same transaction as the business change; this relay
 * publishes unpublished rows to Kafka (at-least-once, in creation order per poll) and marks them published only after the broker acknowledged.
 * Disabled when KAFKA_BOOTSTRAP is empty or the service has no database.
 */
@Component
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final String bootstrap; private final String source; private final ObjectProvider<JdbcTemplate> jdbcProvider; private final ObjectProvider<TransactionTemplate> txProvider; private final ObjectMapper json;
    private volatile KafkaProducer<String, String> producer; private volatile boolean tableMissing;

    public OutboxRelay(@Value("${KAFKA_BOOTSTRAP:}") String bootstrap, @Value("${spring.application.name:unknown}") String source, ObjectProvider<JdbcTemplate> jdbc, ObjectProvider<TransactionTemplate> tx, ObjectMapper json) {
        this.bootstrap = bootstrap; this.source = source; this.jdbcProvider = jdbc; this.txProvider = tx; this.json = json;
    }

    private KafkaProducer<String, String> producer() { if (producer == null) synchronized (this) { if (producer == null) producer = new KafkaProducer<>(KafkaSupport.producer(bootstrap)); } return producer; }

    @Scheduled(fixedDelayString = "${app.outbox.interval-ms:2000}", initialDelay = 15000)
    public void relay() {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable(); TransactionTemplate tx = txProvider.getIfAvailable();
        if (bootstrap.isBlank() || jdbc == null || tx == null || tableMissing) return;
        try {
            tx.executeWithoutResult(st -> {
                List<Map<String, Object>> rows = jdbc.queryForList("select id, aggregate_id, event_type, event_version, payload::text as payload, created_at from outbox_events where published_at is null order by created_at limit 50 for update skip locked");
                for (Map<String, Object> r : rows) {
                    try {
                        EventEnvelope e = new EventEnvelope((UUID) r.get("id"), (String) r.get("event_type"), ((Number) r.get("event_version")).intValue(), ((java.sql.Timestamp) r.get("created_at")).toInstant(), source, String.valueOf(r.get("aggregate_id")), json.readTree((String) r.get("payload")));
                        ProducerRecord<String, String> rec = new ProducerRecord<>(EventEnvelope.TOPIC, e.aggregateId(), json.writeValueAsString(e));
                        rec.headers().add("event-type", e.type().getBytes(StandardCharsets.UTF_8));
                        producer().send(rec).get(8, TimeUnit.SECONDS);
                        jdbc.update("update outbox_events set published_at = ? where id = ?", java.sql.Timestamp.from(Instant.now()), r.get("id"));
                    } catch (Exception ex) { log.warn("Outbox event {} not published yet: {}", r.get("id"), ex.getMessage()); throw new IllegalStateException(ex); } // stop this batch; the transaction keeps earlier rows' marks, retried next tick
                }
            });
        } catch (org.springframework.jdbc.BadSqlGrammarException e) { tableMissing = true; log.info("{} has no outbox table; relay disabled", source); }
        catch (RuntimeException e) { log.debug("Outbox relay tick failed: {}", e.getMessage()); }
    }

    @PreDestroy void close() { if (producer != null) producer.close(java.time.Duration.ofSeconds(2)); }
}