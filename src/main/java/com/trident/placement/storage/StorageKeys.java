package com.trident.placement.storage;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Builds safe, server-generated storage keys. Nothing user-supplied reaches a key except the
 *  registration number, which must be strictly alphanumeric. */
public final class StorageKeys {

    private static final Pattern REGDNO = Pattern.compile("[A-Za-z0-9]{1,40}");
    private static final Pattern EXT = Pattern.compile("[a-z0-9]{1,5}");

    private StorageKeys() {
    }

    /** {@code students/{regdno}/{folder}/{uuid}.{ext}} with folder one of profile | resume | certificates | offers. */
    public static String forStudent(String regdno, String folder, String extension) {
        if (regdno == null || !REGDNO.matcher(regdno).matches()) {
            throw new IllegalArgumentException("Invalid registration number for storage");
        }
        if (!"profile".equals(folder) && !"resume".equals(folder) && !"certificates".equals(folder)
                && !"offers".equals(folder)) {
            throw new IllegalArgumentException("Invalid storage folder");
        }
        String ext = extension == null ? "" : extension.toLowerCase(Locale.ROOT);
        if (!EXT.matcher(ext).matches()) throw new IllegalArgumentException("Invalid file extension");
        return "students/" + regdno + "/" + folder + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
    }
}
