package com.shop.shipping;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The label PDF is hand-built, so check its structure: header, trailer, xref offsets and escaping. */
class LabelPdfTest {
    private static byte[] build(String name, String codText) throws Exception {
        Class<?> c = Class.forName("com.shop.shipping.service.LabelPdf");
        Method m = c.getDeclaredMethod("build", String.class, String.class, String.class, String.class, String.class, List.class, String.class, int.class, String.class, String.class, String.class);
        m.setAccessible(true);
        return (byte[]) m.invoke(null, "EXPRESSBEES", "EB1234567890", "LBL-EB1234567890-1", name, "+919800000004", List.of("12 MG Road", "Bengaluru", "Karnataka"), "560001", 750, codText, "ORD-20261201-ABCDEF", "Seller 0011");
    }

    @Test void producesAWellFormedPdf() throws Exception {
        byte[] pdf = build("Rahul Kumar", "COLLECT ON DELIVERY: INR 965.47");
        String s = new String(pdf, StandardCharsets.ISO_8859_1);
        assertTrue(s.startsWith("%PDF-1.4"));
        assertTrue(s.trim().endsWith("%%EOF"));
        assertTrue(s.contains("EB1234567890"));
        assertTrue(s.contains("COLLECT ON DELIVERY"));
        // every xref entry must point at "<n> 0 obj"
        int xref = Integer.parseInt(s.substring(s.lastIndexOf("startxref") + 10).trim().split("\\s")[0]);
        assertTrue(s.substring(xref).startsWith("xref"));
        String[] rows = s.substring(xref).split("\n");
        int objects = Integer.parseInt(rows[1].split(" ")[1]);
        assertEquals(7, objects);
        for (int i = 1; i < objects; i++) {
            int off = Integer.parseInt(rows[2 + i].substring(0, 10));
            assertTrue(s.substring(off).startsWith(i + " 0 obj"), "object " + i + " offset");
        }
    }

    @Test void escapesPdfSpecialCharactersAndNonLatinText() throws Exception {
        String s = new String(build("A (B) \\ C नमस्ते", null), StandardCharsets.ISO_8859_1);
        assertTrue(s.contains("A \\(B\\) \\\\ C ?????"), "parentheses and backslash escaped, other scripts replaced");
        assertFalse(s.contains("COLLECT ON DELIVERY"), "no COD box for prepaid orders");
    }
}
