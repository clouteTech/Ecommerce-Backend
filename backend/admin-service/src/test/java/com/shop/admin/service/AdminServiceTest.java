package com.shop.admin.service;

import com.shop.admin.domain.Entities.Invitation;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.*;

class AdminServiceTest {
    @Test void sha256IsStableHex() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", AdminService.sha256(""));
        assertEquals(64, AdminService.sha256("token").length());
    }

    @Test void tokensAreUniqueAndUrlSafe() {
        String a = AdminService.newToken(), b = AdminService.newToken();
        assertNotEquals(a, b);
        assertTrue(a.matches("^[A-Za-z0-9_-]{43}$"), a);
    }

    @Test void pendingInvitationPastExpiryIsReportedExpired() {
        Invitation i = new Invitation(); i.setStatus("PENDING"); i.setExpiresAt(Instant.now().minus(1, ChronoUnit.HOURS));
        assertEquals("EXPIRED", AdminService.effective(i));
        i.setExpiresAt(Instant.now().plus(1, ChronoUnit.HOURS));
        assertEquals("PENDING", AdminService.effective(i));
        i.setStatus("ACCEPTED");
        assertEquals("ACCEPTED", AdminService.effective(i));
    }
}