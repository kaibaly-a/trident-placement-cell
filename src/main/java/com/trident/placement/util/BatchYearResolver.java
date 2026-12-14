package com.trident.placement.util;

import java.time.LocalDate;
import java.util.List;

/**
 * Decides which graduating batch (STUDENT.DEGREE_YOP) is the "active placement batch".
 *
 * Nothing is hardcoded: the answer comes from the passout years that actually exist in the
 * database. B.Tech batches graduate around June/July, so from July onward the placement
 * season belongs to NEXT year's passout batch (Dec 2026 -> batch of 2027; Mar 2026 -> 2026).
 * The active batch is the newest existing passout year that is not later than that season.
 */
public final class BatchYearResolver {

    private BatchYearResolver() {
    }

    /** @param yearsNewestFirst distinct passout years, sorted newest first */
    public static Long resolveActiveYear(List<Long> yearsNewestFirst) {
        if (yearsNewestFirst == null || yearsNewestFirst.isEmpty()) return null;

        LocalDate today = LocalDate.now();
        long season = today.getMonthValue() >= 7 ? today.getYear() + 1L : today.getYear();

        for (Long y : yearsNewestFirst) {
            if (y != null && y <= season) return y;
        }
        return yearsNewestFirst.get(yearsNewestFirst.size() - 1);
    }
}
