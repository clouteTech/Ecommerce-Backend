package com.shop.common.event;

import java.util.Properties;

final class KafkaSupport {
    private KafkaSupport() {}

    static Properties producer(String bootstrap) {
        Properties p = new Properties();
        p.put("bootstrap.servers", bootstrap);
        p.put("key.serializer", "org.apache.kafka.common.serialization.StringSerializer");
        p.put("value.serializer", "org.apache.kafka.common.serialization.StringSerializer");
        p.put("acks", "all"); p.put("enable.idempotence", "true"); p.put("retries", "5");
        p.put("max.block.ms", "3000"); p.put("delivery.timeout.ms", "10000"); p.put("request.timeout.ms", "5000");
        return p;
    }

    static Properties consumer(String bootstrap, String group) {
        Properties p = new Properties();
        p.put("bootstrap.servers", bootstrap); p.put("group.id", group);
        p.put("key.deserializer", "org.apache.kafka.common.serialization.StringDeserializer");
        p.put("value.deserializer", "org.apache.kafka.common.serialization.StringDeserializer");
        p.put("enable.auto.commit", "false"); p.put("auto.offset.reset", "earliest"); p.put("max.poll.records", "20");
        return p;
    }
}