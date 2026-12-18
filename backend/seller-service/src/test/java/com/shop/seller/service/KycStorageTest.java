package com.shop.seller.service;

import com.shop.common.web.ApiException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class KycStorageTest {
    @Test void detectsPdfPngAndJpegByContent() {
        assertEquals("application/pdf", KycStorage.detectType("%PDF-1.7 rest".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("image/png", KycStorage.detectType(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0}));
        assertEquals("image/jpeg", KycStorage.detectType(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}));
    }

    @Test void rejectsEverythingElseWhateverTheName() {
        for (byte[] bad : new byte[][]{"plain text".getBytes(StandardCharsets.US_ASCII), "<html><script>alert(1)</script>".getBytes(StandardCharsets.US_ASCII),
                "MZ\u0090\u0000".getBytes(StandardCharsets.ISO_8859_1), new byte[0], new byte[]{'%', 'P'}}) {
            ApiException e = assertThrows(ApiException.class, () -> KycStorage.detectType(bad));
            assertEquals("UNSUPPORTED_FILE", e.code());
        }
    }
}
