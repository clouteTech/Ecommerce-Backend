package com.shop.identity.security;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

/** RFC 6238 TOTP (SHA-1, 6 digits, 30 s) compatible with Google/Microsoft Authenticator. */
@Component
public class TotpService {

    private static final String B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final long STEP_SECONDS = 30;

    public String newSecret() {
        byte[] raw = new byte[20];
        new SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder();
        int buffer = 0, bits = 0;
        for (byte b : raw) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) { sb.append(B32.charAt((buffer >> (bits - 5)) & 31)); bits -= 5; }
        }
        return sb.toString();
    }

    byte[] decode(String base32) {
        String s = base32.replace("=", "").replace(" ", "").toUpperCase();
        ByteBuffer out = ByteBuffer.allocate(s.length() * 5 / 8 + 1);
        int buffer = 0, bits = 0;
        for (char c : s.toCharArray()) {
            int v = B32.indexOf(c);
            if (v < 0) throw new IllegalArgumentException("Invalid base32 secret");
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) { out.put((byte) ((buffer >> (bits - 8)) & 0xff)); bits -= 8; }
        }
        byte[] r = new byte[out.position()];
        out.flip().get(r);
        return r;
    }

    public String codeAt(String secret, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(decode(secret), "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int off = h[h.length - 1] & 0x0f;
            int bin = ((h[off] & 0x7f) << 24) | ((h[off + 1] & 0xff) << 16) | ((h[off + 2] & 0xff) << 8) | (h[off + 3] & 0xff);
            return String.format("%06d", bin % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public long currentStep() { return System.currentTimeMillis() / 1000 / STEP_SECONDS; }

    /** @return the matching time-step (allowing ±1 step clock drift) or -1 if the code is wrong. */
    public long verify(String secret, String code, long atStep) {
        for (long s = atStep - 1; s <= atStep + 1; s++) {
            if (codeAt(secret, s).equals(code)) return s;
        }
        return -1;
    }
}
