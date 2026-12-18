package com.shop.common;

import com.shop.common.crypto.AesGcm;
import com.shop.common.security.JwtService;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CommonTest {

    private static final String SECRET = "unit-test-secret-unit-test-secret-1234";

    @Test
    void jwtRoundTrip() {
        JwtService jwt = new JwtService(SECRET, 60);
        UUID id = UUID.randomUUID();
        var user = jwt.parse(jwt.issue(id, "SELLER", List.of("SELLER")));
        assertEquals(id, user.userId());
        assertEquals("SELLER", user.userType());
    }

    @Test
    void jwtRejectsTamperedAndExpired() {
        JwtService jwt = new JwtService(SECRET, 60);
        String t = jwt.issue(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));
        assertThrows(JwtException.class, () -> jwt.parse(t.substring(0, t.length() - 3) + "abc"));
        JwtService expired = new JwtService(SECRET, -10);
        assertThrows(JwtException.class, () -> jwt.parse(expired.issue(UUID.randomUUID(), "ADMIN", List.of())));
    }

    @Test
    void jwtRejectsShortSecret() {
        assertThrows(IllegalArgumentException.class, () -> new JwtService("short", 60));
    }

    @Test
    void aesRoundTripAndSha() {
        AesGcm aes = new AesGcm(Base64.getEncoder().encodeToString(new byte[32]));
        String ct = aes.encrypt("JBSWY3DPEHPK3PXP");
        assertNotEquals("JBSWY3DPEHPK3PXP", ct);
        assertEquals("JBSWY3DPEHPK3PXP", aes.decrypt(ct));
        assertEquals(64, AesGcm.sha256Hex("x").length());
    }
}
