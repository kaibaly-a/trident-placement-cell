package com.trident.placement.service.student;

import com.trident.placement.entity.PlacementStudentSkill;
import com.trident.placement.exception.ApiException;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Input rules for student-maintained profile fields and skills (pure functions, unit tested). */
public final class ProfileRules {

    public static final int MAX_TEXT = 120;
    public static final int MAX_URL = 300;
    public static final int MAX_SKILL = 40;

    private static final Pattern SKILL_CHARS = Pattern.compile("[\\p{L}\\p{N} +#./&()\\-]+");
    private static final Pattern TEXT_CHARS = Pattern.compile("[\\p{L}\\p{N} ,.'()&/\\-]+");

    private ProfileRules() {
    }

    /** Free text such as location or preferred role; blank becomes null. */
    public static String text(String raw, String label) {
        if (raw == null) return null;
        String v = raw.trim().replaceAll("\\s+", " ");
        if (v.isEmpty()) return null;
        if (v.length() > MAX_TEXT) throw ApiException.badRequest(label + " can be at most " + MAX_TEXT + " characters.");
        if (!TEXT_CHARS.matcher(v).matches()) throw ApiException.badRequest(label + " contains characters that are not allowed.");
        return v;
    }

    /**
     * http(s) URL; blank becomes null. {@code requiredHost} (e.g. "linkedin.com") restricts the site,
     * accepting the host itself and its sub-domains.
     */
    public static String url(String raw, String label, String requiredHost) {
        if (raw == null) return null;
        String v = raw.trim();
        if (v.isEmpty()) return null;
        if (v.length() > MAX_URL) throw ApiException.badRequest(label + " is too long.");
        if (!v.matches("(?i)^https?://.*")) v = "https://" + v;
        URI uri;
        try {
            uri = new URI(v);
        } catch (URISyntaxException e) {
            throw ApiException.badRequest(label + " is not a valid link.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!("http".equals(scheme) || "https".equals(scheme)) || host.isEmpty() || !host.contains(".")
                || uri.getUserInfo() != null) {
            throw ApiException.badRequest(label + " is not a valid link.");
        }
        if (requiredHost != null && !(host.equals(requiredHost) || host.endsWith("." + requiredHost))) {
            throw ApiException.badRequest(label + " must be a " + requiredHost + " link.");
        }
        return uri.toString();
    }

    /** Trimmed, single-spaced skill name. */
    public static String skillName(String raw) {
        String v = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (v.isEmpty()) throw ApiException.badRequest("Enter a skill.");
        if (v.length() > MAX_SKILL) throw ApiException.badRequest("A skill can be at most " + MAX_SKILL + " characters.");
        if (!SKILL_CHARS.matcher(v).matches()) throw ApiException.badRequest("The skill contains characters that are not allowed.");
        return v;
    }

    /** Duplicate key: case-insensitive. */
    public static String skillKey(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    public static String category(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!PlacementStudentSkill.TECHNICAL.equals(v) && !PlacementStudentSkill.SOFT.equals(v)) {
            throw ApiException.badRequest("Choose Technical or Soft skill.");
        }
        return v;
    }
}
