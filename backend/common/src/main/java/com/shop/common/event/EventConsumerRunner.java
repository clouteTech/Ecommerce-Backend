package com.shop.common.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

/**
 * Runs a Kafka consumer on its own thread. Each event is handled with 3 attempts (exponential back-off); an event that still fails goes to the
 * dead-letter topic with its error and is skipped, so one poison message can never block the stream. Offsets are committed after handling,
 * so delivery is at-least-once: handlers MUST be idempotent (use EventEnvelope.eventId).
 */
public class EventConsumerRunner implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(EventConsumerRunner.class);
    private final String bootstrap, group; private final Consumer<EventEnvelope> handler; private final ObjectMapper json; private volatile boolean running = true; private Thread thread;

    public EventConsumerRunner(String bootstrap, String group, ObjectMapper json, Consumer<EventEnvelope> handler) { this.bootstrap = bootstrap; this.group = group; this.json = json; this.handler = handler; }

    public EventConsumerRunner start() {
        if (bootstrap == null || bootstrap.isBlank()) { log.info("Kafka is not configured; consumer {} not started", group); return this; }
        thread = new Thread(this::loop, "kafka-" + group); thread.setDaemon(true); thread.start(); return this;
    }

    private void loop() {
        while (running) {
            try (KafkaConsumer<String, String> c = new KafkaConsumer<>(KafkaSupport.consumer(bootstrap, group)); KafkaProducer<String, String> dlt = new KafkaProducer<>(KafkaSupport.producer(bootstrap))) {
                c.subscribe(List.of(EventEnvelope.TOPIC)); log.info("Consumer group {} subscribed to {}", group, EventEnvelope.TOPIC);
                while (running) {
                    for (ConsumerRecord<String, String> r : c.poll(Duration.ofSeconds(1))) {
                        if (!process(r.value())) { try { dlt.send(new ProducerRecord<>(EventEnvelope.DEAD_LETTER_TOPIC, r.key(), r.value())).get(); } catch (Exception e) { log.error("Dead-letter publish failed: {}", e.getMessage()); } }
                    }
                    c.commitSync();
                }
            } catch (Exception e) { if (running) { log.warn("Consumer {} lost its connection ({}); retrying in 5s", group, e.getMessage()); try { Thread.sleep(5000); } catch (InterruptedException ie) { return; } } }
        }
    }

    boolean process(String value) {
        EventEnvelope e;
        try { e = json.readValue(value, EventEnvelope.class); } catch (Exception ex) { log.error("Unreadable event sent to dead letter: {}", ex.getMessage()); return false; }
        for (int attempt = 1; attempt <= 3; attempt++) {
            try { handler.accept(e); return true; }
            catch (RuntimeException ex) { log.warn("Event {} ({}) attempt {} failed: {}", e.eventId(), e.type(), attempt, ex.getMessage()); try { Thread.sleep(300L * attempt * attempt); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return false; } }
        }
        return false;
    }

    @Override public void close() { running = false; if (thread != null) thread.interrupt(); }
}