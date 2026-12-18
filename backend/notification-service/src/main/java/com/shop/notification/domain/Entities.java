package com.shop.notification.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

public final class Entities {
    private Entities() {}

    @Entity(name = "NotificationTemplate") @Table(name = "notification_templates") @Getter @Setter @NoArgsConstructor
    public static class Template {
        @Id private UUID id; private String code; private String channel; private String subject; private String body; private String status = "ACTIVE";
        @Column(name = "updated_at") private Instant updatedAt;
        @PrePersist @PreUpdate void touch() { updatedAt = Instant.now(); }
    }

    @Entity(name = "Notification") @Table(name = "notifications") @Getter @Setter @NoArgsConstructor
    public static class Notification {
        @Id private UUID id; @Column(name = "user_id") private UUID userId; private String channel; private String title; private String body; private String status;
        @Column(name = "created_at") private Instant createdAt; @Column(name = "template_code") private String templateCode; private String audience = "USER";
        @Column(name = "read_at") private Instant readAt; @Column(name = "email_to") private String emailTo; private String error; private String link; @Column(name = "dedupe_key") private String dedupeKey;
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}