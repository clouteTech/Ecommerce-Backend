package com.shop.identity.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * JPA mapping of the 7 approved identity_db tables. Field set matches the approved schema exactly.
 * Kept in one file because each entity is a plain data holder.
 */
public final class Entities {
    private Entities() {}

    @Entity(name = "User") @Table(name = "users") @Getter @Setter @NoArgsConstructor
    public static class User {
        @Id private UUID id;
        private String username;
        private String email;
        private String phone;
        @Column(name = "user_type") private String userType;
        private String status;
        @Column(name = "failed_login_count") private int failedLoginCount;
        @Column(name = "locked_until") private Instant lockedUntil;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;
        @Column(name = "deleted_at") private Instant deletedAt;

        public User(UUID id) { this.id = id; }
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity @Table(name = "user_credentials") @Getter @Setter @NoArgsConstructor
    public static class Credential {
        @Id @Column(name = "user_id") private UUID userId;
        @Column(name = "password_hash") private String passwordHash;
        private String algorithm = "ARGON2ID";
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;

        public Credential(UUID userId, String hash) { this.userId = userId; this.passwordHash = hash; }
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity @Table(name = "user_mfa_settings") @Getter @Setter @NoArgsConstructor
    public static class MfaSettings {
        @Id @Column(name = "user_id") private UUID userId;
        private String method = "TOTP";
        @Column(name = "secret_ciphertext") private String secretCiphertext;
        @Column(name = "key_ref") private String keyRef = "env/DATA_ENCRYPTION_KEY";
        private boolean enabled;
        @Column(name = "last_used_step") private Long lastUsedStep;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;

        public MfaSettings(UUID userId) { this.userId = userId; }
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity @Table(name = "mfa_challenges") @Getter @Setter @NoArgsConstructor
    public static class MfaChallenge {
        @Id private UUID id;
        @Column(name = "user_id") private UUID userId;
        private String purpose;
        private int attempts;
        private String status = "PENDING";
        @Column(name = "expires_at") private Instant expiresAt;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;

        public MfaChallenge(UUID userId, String purpose, Instant expiresAt) {
            this.id = UUID.randomUUID(); this.userId = userId; this.purpose = purpose; this.expiresAt = expiresAt;
        }
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity @Table(name = "user_sessions") @Getter @Setter @NoArgsConstructor
    public static class Session {
        @Id private UUID id;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "refresh_token_hash") private String refreshTokenHash;
        @Column(name = "previous_token_hash") private String previousTokenHash;
        @Column(name = "mfa_verified_at") private Instant mfaVerifiedAt;
        @Column(name = "expires_at") private Instant expiresAt;
        @Column(name = "revoked_at") private Instant revokedAt;
        @Column(name = "created_at") private Instant createdAt;
        @Column(name = "updated_at") private Instant updatedAt;

        public Session(UUID userId, String hash, Instant mfaVerifiedAt, Instant expiresAt) {
            this.id = UUID.randomUUID(); this.userId = userId; this.refreshTokenHash = hash;
            this.mfaVerifiedAt = mfaVerifiedAt; this.expiresAt = expiresAt;
        }
        @PrePersist void onCreate() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void onUpdate() { updatedAt = Instant.now(); }
    }

    @Entity @Table(name = "login_attempts") @Getter @Setter @NoArgsConstructor
    public static class LoginAttempt {
        @Id private UUID id;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "email_hash") private String emailHash;
        @Column(name = "ip_hash") private String ipHash;
        private String outcome;
        @Column(name = "created_at") private Instant createdAt;

        public LoginAttempt(UUID userId, String emailHash, String ipHash, String outcome) {
            this.id = UUID.randomUUID(); this.userId = userId; this.emailHash = emailHash; this.ipHash = ipHash; this.outcome = outcome;
        }
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }

    @Entity @Table(name = "account_security_events") @Getter @Setter @NoArgsConstructor
    public static class SecurityEvent {
        @Id private UUID id;
        @Column(name = "user_id") private UUID userId;
        @Column(name = "event_type") private String eventType;
        private String severity;
        @Column(name = "created_at") private Instant createdAt;

        public SecurityEvent(UUID userId, String eventType, String severity) {
            this.id = UUID.randomUUID(); this.userId = userId; this.eventType = eventType; this.severity = severity;
        }
        @PrePersist void onCreate() { createdAt = Instant.now(); }
    }
}
