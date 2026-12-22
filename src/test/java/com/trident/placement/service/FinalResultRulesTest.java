package com.trident.placement.service;

import com.trident.placement.enums.ApplicationStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FinalResultRulesTest {

    private static final List<String> ROUNDS = List.of("APTITUDE", "GD", "PI", "HR");

    @Test
    void allPassedIsReady() {
        Map<String, String> s = Map.of("APTITUDE", "PASSED", "GD", "PASSED", "PI", "PASSED", "HR", "PASSED");
        assertTrue(FinalResultRules.allRoundsPassed(ROUNDS, s));
        assertTrue(FinalResultRules.roundsNotPassed(ROUNDS, s).isEmpty());
    }

    @Test
    void pendingFailedOrMissingRoundsBlockSelection() {
        Map<String, String> s = Map.of("APTITUDE", "PASSED", "GD", "FAILED", "PI", "PENDING");
        assertFalse(FinalResultRules.allRoundsPassed(ROUNDS, s));
        assertEquals(List.of("GD", "PI", "HR"), FinalResultRules.roundsNotPassed(ROUNDS, s));
    }

    @Test
    void driveWithoutRoundsCountsAsCleared() {
        assertTrue(FinalResultRules.allRoundsPassed(List.of(), Map.of()));
    }

    @Test
    void resetGoesBackToShortlistedOnlyIfARoundWasPassed() {
        assertEquals(ApplicationStatus.SHORTLISTED,
            FinalResultRules.statusAfterReset(Map.of("APTITUDE", "PASSED", "GD", "FAILED")));
        assertEquals(ApplicationStatus.APPLIED,
            FinalResultRules.statusAfterReset(Map.of("APTITUDE", "PENDING")));
    }

    @Test
    void onlyApprovedAndRejectedAreFinal() {
        assertTrue(FinalResultRules.isFinal(ApplicationStatus.APPROVED));
        assertTrue(FinalResultRules.isFinal(ApplicationStatus.REJECTED));
        assertFalse(FinalResultRules.isFinal(ApplicationStatus.SHORTLISTED));
        assertFalse(FinalResultRules.isFinal(ApplicationStatus.APPLIED));
        assertFalse(FinalResultRules.isFinal(null));
    }
}
