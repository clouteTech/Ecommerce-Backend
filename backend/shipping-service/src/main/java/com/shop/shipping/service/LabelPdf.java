package com.shop.shipping.service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Minimal single-page 4x6 inch PDF (Helvetica text + a Code 39 barcode of the tracking number). No external library. */
final class LabelPdf {
    private LabelPdf() {}

    // Code 39: n = narrow, w = wide; 9 elements (bar, space, bar, ...) per character
    private static final Map<Character, String> C39 = Map.ofEntries(
            Map.entry('0', "nnnwwnwnn"), Map.entry('1', "wnnwnnnnw"), Map.entry('2', "nnwwnnnnw"), Map.entry('3', "wnwwnnnnn"), Map.entry('4', "nnnwwnnnw"),
            Map.entry('5', "wnnwwnnnn"), Map.entry('6', "nnwwwnnnn"), Map.entry('7', "nnnwnnwnw"), Map.entry('8', "wnnwnnwnn"), Map.entry('9', "nnwwnnwnn"),
            Map.entry('A', "wnnnnwnnw"), Map.entry('B', "nnwnnwnnw"), Map.entry('C', "wnwnnwnnn"), Map.entry('D', "nnnnwwnnw"), Map.entry('E', "wnnnwwnnn"),
            Map.entry('F', "nnwnwwnnn"), Map.entry('G', "nnnnnwwnw"), Map.entry('H', "wnnnnwwnn"), Map.entry('I', "nnwnnwwnn"), Map.entry('J', "nnnnwwwnn"),
            Map.entry('K', "wnnnnnnww"), Map.entry('L', "nnwnnnnww"), Map.entry('M', "wnwnnnnwn"), Map.entry('N', "nnnnwnnww"), Map.entry('O', "wnnnwnnwn"),
            Map.entry('P', "nnwnwnnwn"), Map.entry('Q', "nnnnnnwww"), Map.entry('R', "wnnnnnwwn"), Map.entry('S', "nnwnnnwwn"), Map.entry('T', "nnnnwnwwn"),
            Map.entry('U', "wwnnnnnnw"), Map.entry('V', "nwwnnnnnw"), Map.entry('W', "wwwnnnnnn"), Map.entry('X', "nwnnwnnnw"), Map.entry('Y', "wwnnwnnnn"),
            Map.entry('Z', "nwwnwnnnn"), Map.entry('-', "nwnnnnwnw"), Map.entry('*', "nwnnwnwnn"));

    /** Text safe for a PDF string in the standard Latin-1 font: anything else becomes '?'. */
    static String safe(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : (s == null ? "" : s).toCharArray()) { if (c == '(' || c == ')' || c == '\\') b.append('\\').append(c); else if (c >= 32 && c < 127) b.append(c); else b.append('?'); }
        return b.toString();
    }

    static byte[] build(String carrier, String tracking, String labelNumber, String toName, String phone, List<String> addressLines, String postal, int weightGrams, String codText, String orderNumber, String from) {
        StringBuilder c = new StringBuilder();
        c.append("1.5 w 10 10 268 412 re S\n");                                                          // border
        text(c, 18, 392, 14, "F2", carrier + " SHIPPING LABEL");
        c.append("0.5 w 10 380 m 278 380 l S\n");
        text(c, 18, 362, 8, "F1", "SHIP TO");
        text(c, 18, 346, 13, "F2", toName);
        int y = 330; for (String l : addressLines) { text(c, 18, y, 11, "F1", l); y -= 14; }
        text(c, 18, y, 13, "F2", "PIN " + postal); y -= 16; text(c, 18, y, 10, "F1", "Phone: " + phone);
        c.append("0.5 w 10 250 m 278 250 l S\n");
        text(c, 18, 234, 9, "F1", "Order " + orderNumber + "    Weight " + weightGrams + " g");
        text(c, 18, 220, 9, "F1", "From: " + from);
        if (codText != null) { c.append("2 w 18 186 252 26 re S\n"); text(c, 24, 194, 14, "F2", codText); }
        // barcode
        String code = "*" + tracking.toUpperCase().replaceAll("[^A-Z0-9-]", "") + "*"; double x = 22, narrow = 1.1, wide = 2.9, top = 160, h = 56;
        for (char ch : code.toCharArray()) {
            String p = C39.get(ch); if (p == null) continue;
            for (int i = 0; i < 9; i++) { double w = p.charAt(i) == 'w' ? wide : narrow; if (i % 2 == 0) c.append(String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f %.2f re f\n", x, top - h, w, h)); x += w; }
            x += narrow;
        }
        text(c, 22, 90, 12, "F2", tracking); text(c, 22, 74, 8, "F1", "Label " + labelNumber);
        byte[] content = c.toString().getBytes(StandardCharsets.ISO_8859_1);

        List<byte[]> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R >>".getBytes(StandardCharsets.ISO_8859_1));
        objs.add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>".getBytes(StandardCharsets.ISO_8859_1));
        objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 288 432] /Contents 4 0 R /Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> >>".getBytes(StandardCharsets.ISO_8859_1));
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.writeBytes(("<< /Length " + content.length + " >>\nstream\n").getBytes(StandardCharsets.ISO_8859_1)); stream.writeBytes(content); stream.writeBytes("endstream".getBytes(StandardCharsets.ISO_8859_1));
        objs.add(stream.toByteArray());
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>".getBytes(StandardCharsets.ISO_8859_1));
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>".getBytes(StandardCharsets.ISO_8859_1));

        ByteArrayOutputStream out = new ByteArrayOutputStream(); out.writeBytes("%PDF-1.4\n".getBytes(StandardCharsets.ISO_8859_1));
        int[] off = new int[objs.size() + 1];
        for (int i = 0; i < objs.size(); i++) { off[i + 1] = out.size(); out.writeBytes(((i + 1) + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1)); out.writeBytes(objs.get(i)); out.writeBytes("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1)); }
        int xref = out.size(); StringBuilder x2 = new StringBuilder("xref\n0 " + (objs.size() + 1) + "\n0000000000 65535 f \n");
        for (int i = 1; i <= objs.size(); i++) x2.append(String.format("%010d 00000 n \n", off[i]));
        x2.append("trailer\n<< /Size ").append(objs.size() + 1).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.writeBytes(x2.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static void text(StringBuilder c, int x, int y, int size, String font, String s) { c.append("BT /").append(font).append(' ').append(size).append(" Tf ").append(x).append(' ').append(y).append(" Td (").append(safe(s)).append(") Tj ET\n"); }
}
