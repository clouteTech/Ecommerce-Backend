package com.shop.identity;

import com.shop.identity.security.TotpService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TotpServiceTest {

    private final TotpService totp = new TotpService();

    @Test
    void matchesRfc6238Vector() {
        // RFC 6238 Appendix B, SHA-1 secret "12345678901234567890" (base32 GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ), T=59s -> step 1
        assertEquals("287082", totp.codeAt("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", 1));
    }

    @Test
    void acceptsDriftOfOneStepButNotMore() {
        String secret = totp.newSecret();
        long now = 1_000_000L;
        assertEquals(now - 1, totp.verify(secret, totp.codeAt(secret, now - 1), now));
        assertEquals(-1, totp.verify(secret, totp.codeAt(secret, now - 5), now));
    }

    @Test
    void generatedSecretIsValidBase32() {
        String s = totp.newSecret();
        assertEquals(32, s.length());
        assertDoesNotThrow(() -> totp.codeAt(s, 1));
    }
}
