package com.trident.placement.service.placement;

import com.trident.placement.entity.PlacementOffer;
import com.trident.placement.enums.JoiningStatus;
import com.trident.placement.enums.OfferStatus;
import com.trident.placement.exception.ApiException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Rules of the offer and joining lifecycles.
 *
 *  Placed     the portal's existing rule: the student has an APPROVED application.
 *  Final      the student's ACCEPTED offer; at most one per student.
 *  Confirmed  the final offer once its offer letter is verified. Joining is tracked only from here.
 *
 * Three separate facts, each with its own actor: the student accepts or declines, the TPO verifies
 * the offer letter, and the TPO records joining. None of them implies another.
 */
public final class OfferRules {

    /** Values the job-description form already uses. */
    public static final List<String> EMPLOYMENT_TYPES = List.of("Full Time", "Internship", "Part Time", "Contract");

    public static final int MAX_NOTES = 1000;
    public static final int MAX_REASON = 500;
    private static final BigDecimal MAX_CTC = new BigDecimal("999.99");

    private static final Map<OfferStatus, Set<OfferStatus>> OFFER = Map.of(
            OfferStatus.RECEIVED, EnumSet.of(OfferStatus.PENDING_RESPONSE, OfferStatus.WITHDRAWN),
            OfferStatus.PENDING_RESPONSE, EnumSet.of(OfferStatus.ACCEPTED, OfferStatus.DECLINED, OfferStatus.WITHDRAWN),
            OfferStatus.ACCEPTED, EnumSet.of(OfferStatus.PENDING_RESPONSE, OfferStatus.WITHDRAWN),
            OfferStatus.DECLINED, EnumSet.of(OfferStatus.PENDING_RESPONSE),
            OfferStatus.WITHDRAWN, EnumSet.of(OfferStatus.PENDING_RESPONSE));

    private static final Map<JoiningStatus, Set<JoiningStatus>> JOINING = Map.of(
            JoiningStatus.PENDING, EnumSet.of(JoiningStatus.JOINED, JoiningStatus.DELAYED, JoiningStatus.DID_NOT_JOIN),
            JoiningStatus.DELAYED, EnumSet.of(JoiningStatus.JOINED, JoiningStatus.DELAYED, JoiningStatus.DID_NOT_JOIN),
            JoiningStatus.JOINED, EnumSet.of(JoiningStatus.PENDING),
            JoiningStatus.DID_NOT_JOIN, EnumSet.of(JoiningStatus.PENDING));

    private OfferRules() {
    }

    /** Accepting and declining belong to the student; staff can only send, reopen or withdraw an offer. */
    public static boolean isStudentDecision(OfferStatus s) {
        return s == OfferStatus.ACCEPTED || s == OfferStatus.DECLINED;
    }

    public static boolean canMove(OfferStatus from, OfferStatus to) {
        return OFFER.get(from).contains(to);
    }

    /** Offer statuses the placement office can set now. A joined student's offer is locked. */
    public static List<OfferStatus> nextStaffStatuses(PlacementOffer o) {
        if (o == null || o.getJoiningStatus() == JoiningStatus.JOINED) return List.of();
        return OFFER.get(o.getOfferStatus()).stream().filter(s -> !isStudentDecision(s)).toList();
    }

    /** Joining statuses this offer can move to now; none until the offer is confirmed. */
    public static List<JoiningStatus> nextJoiningStatuses(PlacementOffer o) {
        if (o == null || !o.isConfirmed()) return List.of();
        return List.copyOf(JOINING.get(o.getJoiningStatus()));
    }

    /** Ending an offer, or going back to an earlier stage, must be explained. */
    public static boolean needsReason(OfferStatus from, OfferStatus to) {
        return to == OfferStatus.DECLINED || to == OfferStatus.WITHDRAWN
                || (to == OfferStatus.PENDING_RESPONSE && from != OfferStatus.RECEIVED);
    }

    public static boolean needsReason(JoiningStatus to) {
        return to != JoiningStatus.JOINED;
    }

    /** The offer still counts, so its application must not be moved out of "selected". */
    public static boolean isActive(OfferStatus s) {
        return s == OfferStatus.RECEIVED || s == OfferStatus.PENDING_RESPONSE || s == OfferStatus.ACCEPTED;
    }

    // ── field validation ─────────────────────────────────────────────────────

    public static void checkDates(LocalDate selection, LocalDate release, LocalDate response,
                                  LocalDate expectedJoining, LocalDate actualJoining, LocalDate today) {
        notInFuture(selection, "Selection date", today);
        notInFuture(release, "Offer release date", today);
        notInFuture(response, "Response date", today);
        notInFuture(actualJoining, "Actual joining date", today);
        notBefore(release, "Offer release date", selection, "the selection date");
        notBefore(response, "Response date", release, "the offer release date");
        notBefore(expectedJoining, "Expected joining date", release, "the offer release date");
        notBefore(actualJoining, "Actual joining date", release, "the offer release date");
    }

    private static void notInFuture(LocalDate d, String label, LocalDate today) {
        if (d != null && d.isAfter(today)) throw ApiException.badRequest(label + " cannot be in the future.");
    }

    private static void notBefore(LocalDate d, String label, LocalDate other, String otherLabel) {
        if (d != null && other != null && d.isBefore(other)) {
            throw ApiException.badRequest(label + " cannot be before " + otherLabel + ".");
        }
    }

    public static BigDecimal ctc(BigDecimal v) {
        if (v == null) return null;
        if (v.signum() <= 0 || v.compareTo(MAX_CTC) > 0) {
            throw ApiException.badRequest("Annual CTC must be between 0.01 and 999.99 lakhs.");
        }
        if (v.stripTrailingZeros().scale() > 2) throw ApiException.badRequest("Annual CTC can have at most 2 decimals.");
        return v.setScale(2);
    }

    /** One of {@link #EMPLOYMENT_TYPES}, ignoring case and hyphens ("Full-Time" → "Full Time"). */
    public static String employmentType(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return matchEmploymentType(raw).orElseThrow(() -> ApiException.badRequest(
                "Employment type must be one of: " + String.join(", ", EMPLOYMENT_TYPES) + "."));
    }

    public static java.util.Optional<String> matchEmploymentType(String raw) {
        if (raw == null) return java.util.Optional.empty();
        String key = raw.trim().replace('-', ' ').replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return EMPLOYMENT_TYPES.stream().filter(t -> t.toLowerCase(Locale.ROOT).equals(key)).findFirst();
    }

    /** Trimmed text without control characters (line breaks are kept), or null when blank. */
    public static String text(String raw, String label, int max) {
        if (raw == null) return null;
        String v = raw.replace("\r\n", "\n").replaceAll("[\\p{Cntrl}&&[^\n]]", " ").trim();
        if (v.isEmpty()) return null;
        if (v.length() > max) throw ApiException.badRequest(label + " can be at most " + max + " characters.");
        return v;
    }
}
