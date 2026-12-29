package com.trident.placement.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Reads a student's date of birth and admission year from the ERP in the form BPUT needs. */
@Component
@Slf4j
public class SessionCalculator {

    /** Null when it is missing or not a year. */
    public Integer admissionYear(String value) {
        if (value == null || !value.trim().matches("(19|20)\\d{2}")) return null;
        return Integer.valueOf(value.trim());
    }

    /**
     * Converts DOB from Oracle format (DD-MON-YY or DD/MM/YYYY) to YYYY-MM-DD.
     * BPUT API requires YYYY-MM-DD format.
     *
     * Handles common Oracle date string formats. Null when it is missing or in another format.
     */
    public String normalizeDob(String dob) {
        if (dob == null || dob.isBlank()) return null;

        dob = dob.trim();

        // Already in YYYY-MM-DD format
        if (dob.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return dob;
        }

        // DD/MM/YYYY → YYYY-MM-DD
        if (dob.matches("\\d{2}/\\d{2}/\\d{4}")) {
            String[] parts = dob.split("/");
            return parts[2] + "-" + parts[1] + "-" + parts[0];
        }

        // DD-MM-YYYY → YYYY-MM-DD
        if (dob.matches("\\d{2}-\\d{2}-\\d{4}")) {
            String[] parts = dob.split("-");
            return parts[2] + "-" + parts[1] + "-" + parts[0];
        }

        // DD-MON-YY (Oracle default: 13-MAR-01) → YYYY-MM-DD
        if (dob.matches("\\d{2}-[A-Z]{3}-\\d{2}")) {
            String[] parts = dob.split("-");
            String day   = parts[0];
            String month = monthToNumber(parts[1]);
            int    yr    = Integer.parseInt(parts[2]);
            // 2-digit year: assume 00-30 = 2000s, 31-99 = 1900s
            String year = yr <= 30
                    ? String.format("20%02d", yr)
                    : String.format("19%02d", yr);
            return year + "-" + month + "-" + day;
        }

        log.warn("A date of birth is in an unknown format");
        return null;
    }

    private String monthToNumber(String mon) {
        return switch (mon.toUpperCase()) {
            case "JAN" -> "01"; case "FEB" -> "02"; case "MAR" -> "03";
            case "APR" -> "04"; case "MAY" -> "05"; case "JUN" -> "06";
            case "JUL" -> "07"; case "AUG" -> "08"; case "SEP" -> "09";
            case "OCT" -> "10"; case "NOV" -> "11"; case "DEC" -> "12";
            default    -> "01";
        };
    }
}
