package com.trident.placement.enums;

import java.util.Locale;
import java.util.Optional;

/** The institutions whose students use this placement cell. Stored by name (TAT / TACT). */
public enum Institution {
    TAT, TACT;

    /** Lenient lookup: the ERP holds values such as "tat" and "TACT ". */
    public static Optional<Institution> parse(String value) {
        if (value == null) return Optional.empty();
        String v = value.trim().toUpperCase(Locale.ROOT);
        for (Institution i : values()) if (i.name().equals(v)) return Optional.of(i);
        return Optional.empty();
    }
}
