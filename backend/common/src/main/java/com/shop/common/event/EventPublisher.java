package com.shop.common.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Direct publisher for services without a relational outbox (the MongoDB catalogue). Best effort: failures are logged, never thrown into the business flow. */
@Component
public class EventPublisher {
    private static final Logger log = LoggerFactory.getLogger(EventPublisher.class);
    private final String bootstrap; private final String source; private final ObjectMapper json; private volatile KafkaProducer<String, String> producer;

    public EventPublisher(@Value("${KAFKA_BOOTSTRAP:}") String bootstrap, @Value("${spring.application.name:unknown}") String source, ObjectMapper json) { this.bootstrap = bootstrap; this.source = source; this.json = json; }

    public void publish(String type, String aggregateId, Map<String, Object> data) {
        if (bootstrap.isBlank()) return;
        try {
            if (producer == null) synchronized (this) { if (producer == null) producer = new KafkaProducer<>(KafkaSupport.producer(bootstrap)); }
            EventEnvelope e = new EventEnvelope(UUID.randomUUID(), type, 1, Instant.now(), source, aggregateId, json.valueToTree(data));
            ProducerRecord<String, String> rec = new ProducerRecord<>(EventEnvelope.TOPIC, aggregateId, json.writeValueAsString(e));
            rec.headers().add("event-type", type.getBytes(StandardCharsets.UTF_8));
            producer.send(rec, (md, ex) -> { if (ex != null) log.warn("Event {} not published: {}", type, ex.getMessage()); });
        } catch (Exception ex) { log.warn("Event {} not published: {}", type, ex.getMessage()); }
    }

    @PreDestroy void close() { if (producer != null) producer.close(java.time.Duration.ofSeconds(2)); }
}