package com.trident.placement.util;

/**
 * Minimal CSV helpers. Text that starts with = + - @ (or tab / CR) is prefixed with an
 * apostrophe so Excel / Sheets never evaluate a student-supplied value as a formula.
 */
public final class CsvUtil {

    private CsvUtil() {
    }

    public static String cell(Object value) {
        if (value == null) return "";
        if (value instanceof Number || value instanceof Boolean) return String.valueOf(value);

        String v = String.valueOf(value);
        if (!v.isEmpty()) {
            char c = v.charAt(0);
            if (c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r') {
                v = "'" + v;
            }
        }
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    public static String row(Object... cells) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(cell(cells[i]));
        }
        return sb.toString();
    }
}
