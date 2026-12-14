package com.trident.placement.dto.tpo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Responses for the redesigned TPO dashboard (/api/tpo/dashboard/**).
 *
 * Every number comes from a database query; nothing is estimated or filled in.
 * Batch scoping: a "batch" is STUDENT.DEGREE_YOP. Drives are NOT reliably tied to a batch
 * (DRIVES.PASSOUT_YEAR may be empty), so drive-level counts are scoped through the batch's
 * students (assigned in eligible_drives or applied in applications).
 */
public final class TpoDashboardDtos {

    private TpoDashboardDtos() {
    }

    // ── Drive summary (portal-wide) ───────────────────────────────────────────

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DriveSummary {
        /** STATUS = OPEN and LAST_DATE today or later. */
        private long open;
        /** STATUS = OPEN but LAST_DATE already passed (still accepting nothing; needs closing). */
        private long openPastDeadline;
        private long draft;
        private long closed;
        private long total;
    }

    // ── Action Center ─────────────────────────────────────────────────────────

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActionCenter {
        private Long passoutYear;
        @Builder.Default
        private List<DriveAction> incompleteDrives = new ArrayList<>();
        @Builder.Default
        private List<DriveAction> upcomingDeadlines = new ArrayList<>();
        @Builder.Default
        private List<DriveAction> pendingResults = new ArrayList<>();
        @Builder.Default
        private List<StudentFollowUp> studentFollowUps = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DriveAction {
        private Long driveId;
        private String company;
        private String role;
        /** DRAFT | OPEN | CLOSED */
        private String status;
        /** ISO date (yyyy-MM-dd) or null */
        private String lastDate;
        /** Days until LAST_DATE (negative when passed), null when no date. */
        private Long daysLeft;
        /** Human-readable reasons, e.g. "Not published", "No job description". */
        @Builder.Default
        private List<String> issues = new ArrayList<>();
        /** Batch students who applied. */
        private long applicants;
        /** Batch students assigned (eligible_drives) but not applied yet. */
        private long notAppliedYet;
        /** Batch applications still APPLIED or SHORTLISTED. */
        private long undecidedApplications;
        /** Batch round decisions still PENDING. */
        private long pendingRoundDecisions;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class StudentFollowUp {
        /** IDLE_ELIGIBLE | CGPA_MISSING | REJECTED_EVERYWHERE */
        private String type;
        private String title;
        private String description;
        private long count;
        /** Student Management filters that list exactly these students. */
        private String placementStatus;
        private String eligibility;
        private boolean cgpaMissing;
    }

    // ── Recent drives ─────────────────────────────────────────────────────────

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RecentDrives {
        private Long passoutYear;
        @Builder.Default
        private List<RecentDrive> drives = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RecentDrive {
        private Long driveId;
        private String company;
        private String role;
        private String driveType;
        private Double lpa;
        /** DRAFT | OPEN | CLOSED as stored */
        private String status;
        /** OPEN drive whose deadline has passed */
        private boolean deadlinePassed;
        private String lastDate;
        private String createdAt;
        /** DRIVES.PASSOUT_YEAR, may be null */
        private Long drivePassoutYear;
        private boolean hasJobDescription;
        // batch-scoped counts
        private long assigned;
        private long applicants;
        private long shortlisted;
        private long selected;
        private long rejected;
    }

    // ── Activity timeline ─────────────────────────────────────────────────────

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActivityFeed {
        private Long passoutYear;
        private int days;
        @Builder.Default
        private List<ActivityEvent> events = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActivityEvent {
        /** ISO date-time of the underlying record. */
        private String at;
        /** DRIVE_CREATED | APPLICATIONS | ROUND_RESULT | OFFER | NOTIFICATION */
        private String type;
        private String title;
        private String detail;
        /** Who acted, only when the record stores it (round decisions). Null otherwise. */
        private String actor;
        private Long driveId;
        private String regdno;
    }
}
