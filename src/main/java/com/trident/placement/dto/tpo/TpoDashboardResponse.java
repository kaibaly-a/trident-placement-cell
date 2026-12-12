package com.trident.placement.dto.tpo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Response for GET /api/tpo/dashboard
 *
 * Cohort = students of one graduating batch (STUDENT.DEGREE_YOP = passoutYear).
 * "Placed" = cohort student with at least one APPROVED application.
 * Drive counts are portal-wide (drives are not tied to a single batch).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TpoDashboardResponse {

    private Long passoutYear;
    private List<Long> availableYears;

    // ── Cohort ────────────────────────────────────────────────────────────────
    private long cohortSize;
    private long registeredStudents;   // applied to at least one drive
    private long placedStudents;
    private long unplacedStudents;
    private double placementPercent;

    // ── Drives (portal-wide) ──────────────────────────────────────────────────
    private long totalDrives;
    private long openDrives;
    private long draftDrives;
    private long closedDrives;

    // ── Applications (cohort only) ────────────────────────────────────────────
    private long totalApplications;
    private long appliedCount;
    private long shortlistedCount;
    private long approvedCount;
    private long rejectedCount;

    private List<Alert> alerts;
    private List<UpcomingDrive> upcomingDrives;
    private List<BranchStat> branchStats;

    /** Something the TPO should act on. type: CLOSING_SOON | NEEDS_SHORTLISTING | DRAFT_PENDING */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Alert {
        private String type;
        private String severity;   // high | warning | info
        private Long driveId;
        private String company;
        private String role;
        private String message;
        private String dueDate;    // ISO yyyy-MM-dd, may be null
        private long count;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpcomingDrive {
        private Long driveId;
        private String company;
        private String role;
        private Double lpa;
        private String lastDate;   // ISO yyyy-MM-dd
        private long daysLeft;
        private long applicants;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BranchStat {
        private String branch;
        private long eligible;
        private long placed;
        private double placementPercent;
    }
}
