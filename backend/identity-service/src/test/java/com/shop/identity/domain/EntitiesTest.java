package com.shop.identity.domain;

import com.shop.identity.domain.Entities.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EntitiesTest {
    @Test void newChallengeIsPendingWithGeneratedIdAndNoAttempts() {
        UUID user = UUID.randomUUID(); Instant exp = Instant.now().plusSeconds(60);
        MfaChallenge c = new MfaChallenge(user, "LOGIN", exp);
        assertThat(c.getId()).isNotNull(); assertThat(c.getStatus()).isEqualTo("PENDING"); assertThat(c.getAttempts()).isZero(); assertThat(c.getUserId()).isEqualTo(user); assertThat(c.getExpiresAt()).isEqualTo(exp);
        assertThat(new MfaChallenge(user, "LOGIN", exp).getId()).isNotEqualTo(c.getId());
    }
    @Test void newSessionStartsActiveWithGeneratedId() {
        Session s = new Session(UUID.randomUUID(), "hash", Instant.now(), Instant.now().plusSeconds(10));
        assertThat(s.getId()).isNotNull(); assertThat(s.getRevokedAt()).isNull(); assertThat(s.getPreviousTokenHash()).isNull(); assertThat(s.getRefreshTokenHash()).isEqualTo("hash");
    }
    @Test void credentialDefaultsToArgon2id() { assertThat(new Credential(UUID.randomUUID(), "h").getAlgorithm()).isEqualTo("ARGON2ID"); }
    @Test void mfaSettingsDefaultToTotpDisabledWithNoUsedStep() {
        MfaSettings m = new MfaSettings(UUID.randomUUID());
        assertThat(m.getMethod()).isEqualTo("TOTP"); assertThat(m.isEnabled()).isFalse(); assertThat(m.getLastUsedStep()).isNull();
    }
    @Test void userStartsUnlockedWithZeroFailures() {
        User u = new User(UUID.randomUUID());
        assertThat(u.getFailedLoginCount()).isZero(); assertThat(u.getLockedUntil()).isNull(); assertThat(u.getDeletedAt()).isNull();
    }
    @Test void loginAttemptAndSecurityEventGetIds() {
        assertThat(new LoginAttempt(null, "e", "i", "SUCCESS").getId()).isNotNull();
        SecurityEvent e = new SecurityEvent(UUID.randomUUID(), "X", "INFO"); assertThat(e.getId()).isNotNull(); assertThat(e.getSeverity()).isEqualTo("INFO");
    }
}
