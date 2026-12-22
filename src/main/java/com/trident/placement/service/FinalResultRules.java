package com.trident.placement.service;

import com.trident.placement.enums.ApplicationStatus;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Rules connecting elimination-round results to the overall application status
 * (which is what the student sees in their application tracker).
 *
 *   APPLIED      → applied, no round cleared yet (or not yet told)
 *   SHORTLISTED  → told they cleared at least one round; still in the process
 *   APPROVED     → final result: selected (only when every elimination round is PASSED)
 *   REJECTED     → final result: not selected
 */
public final class FinalResultRules {

    public static final String FINAL_ROUND = "FINAL_RESULT";

    private FinalResultRules() {
    }

    public static boolean isFinal(ApplicationStatus s) {
        return s == ApplicationStatus.APPROVED || s == ApplicationStatus.REJECTED;
    }

    /** Rounds that are not PASSED (empty list = the student cleared everything). */
    public static List<String> roundsNotPassed(List<String> rounds, Map<String, String> statusByRound) {
        return rounds.stream()
                .filter(r -> !"PASSED".equals(statusByRound.get(r)))
                .collect(Collectors.toList());
    }

    /** Every elimination round PASSED. A drive without elimination rounds counts as cleared. */
    public static boolean allRoundsPassed(List<String> rounds, Map<String, String> statusByRound) {
        return roundsNotPassed(rounds, statusByRound).isEmpty();
    }

    /** Status to return to when a final result is reset. */
    public static ApplicationStatus statusAfterReset(Map<String, String> statusByRound) {
        return statusByRound.values().stream().anyMatch("PASSED"::equals)
                ? ApplicationStatus.SHORTLISTED : ApplicationStatus.APPLIED;
    }
}
