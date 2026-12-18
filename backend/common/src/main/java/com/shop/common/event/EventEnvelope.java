package com.shop.common.event;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * The contract of every event on topic {@value #TOPIC}. Consumers must ignore unknown fields and unknown types.
 * eventId is the outbox row id: stable across retries, so consumers can de-duplicate. version is bumped on breaking payload changes.
 */
public record EventEnvelope(UUID eventId, String type, int version, Instant occurredAt, String source, String aggregateId, JsonNode data) {
    public static final String TOPIC = "shop.events";
    public static final String DEAD_LETTER_TOPIC = "shop.events.dlt";
}