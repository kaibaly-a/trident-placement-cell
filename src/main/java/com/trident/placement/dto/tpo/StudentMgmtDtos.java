package com.trident.placement.dto.tpo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Request / response objects for the TPO Student Management module
 * (/api/tpo/student-mgmt/**).
 *
 * Placement-status definitions (used identically by the list, the statistics and the
 * branch analytics, so a student is never counted twice):
 *   PLACED        at least one APPROVED application (offer)
 *   IN_PROCESS    no offer, but at least one APPLIED / SHORTLISTED application
 *   NOT_SELECTED  no offer, applied at least once, every application REJECTED
 *   NOT_APPLIED   has never applied to a drive
 * "Unplaced" = everything except PLACED.  "Multiple offers" is a subset of PLACED.
 */
public final class StudentMgmtDtos {

    private StudentMgmtDtos() {
    }

    // ── Query parameters (bound from the URL) ─────────────────────────────────

    @Data
    @NoArgsConstructor
    public static class StudentFilter {
        /** BATCH (default) | ALUMNI | ALL | UNASSIGNED */
        private String scope;
        private Long passoutYear;
        private String admissionYear;
        private String branch;
        /** PLACED | UNPLACED | MULTIPLE_OFFERS | IN_PROCESS | AWAITING_RESULT | APPLIED_ONLY | NOT_SELECTED | NOT_APPLIED | APPLIED_NO_OFFER */
        private String placementStatus;
        /** ELIGIBLE | NOT_ELIGIBLE | UPCOMING (unplaced, eligible for an open drive not yet applied to) */
        private String eligibility;
        /** APPLIED | SHORTLISTED | APPROVED | REJECTED - student has an application in this status */
        private String applicationStatus;
        private BigDecimal minCgpa;
        private BigDecimal maxCgpa;
        private Boolean cgpaMissing;
        /**
         * 10th / 12th percentage: ANY (default) | NON_CAREER (recorded and below 60) | 60 | 70 | 80 | 90
         * (recorded and at least that value). Missing or zero values only pass ANY.
         */
        private String tenthPct;
        private String twelfthPct;
        /** YES | NO - the student has uploaded a resume (staff only) */
        private String resume;
        /** Skills separated by commas; the student must have all of them (staff only) */
        private String skills;
        private String q;
        /** name | regdno | branch | passoutYear | cgpa | tenth | twelfth | applications | offers */
        private String sort;
        private String dir;
        private int page = 0;
        private int size = 20;
    }

    // ── Batches ───────────────────────────────────────────────────────────────

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BatchOption {
        private Long year;
        private long studentCount;
        /** ACTIVE | UPCOMING | PREVIOUS */
        private String category;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BatchInfo {
        private Long activeYear;
        private List<BatchOption> batches;
        private List<String> admissionYears;
        private long totalStudents;
        private long alumniCount;
        private long studentsWithoutPassoutYear;
        private boolean allScopeEnabled;
    }

    // ── List ──────────────────────────────────────────────────────────────────

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Row {
        private String regdno;
        private String name;
        private String email;
        private String phone;
        private String branch;
        private String course;
        private Long passoutYear;
        private String admissionYear;
        private Double cgpa;
        private String cgpaUpdatedAt;
        /** STUDENT_CAREER.TENTHPERCENTAGE / TWELVTHPERCENTAGE; null when not recorded */
        private Double tenthPercentage;
        private Double twelfthPercentage;
        private long totalApplications;
        private long activeApplications;
        private long offers;
        private long eligibleDrives;
        /** PLACED | IN_PROCESS | NOT_SELECTED | NOT_APPLIED */
        private String placementStatus;
        /** Null when the caller is not signed in as staff. */
        private Boolean hasResume;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PageResult {
        private List<Row> content;
        private int page;
        private int size;
        private long totalElements;
        private int totalPages;
        /** The batch actually used (resolved default or the one requested). Null for non-batch scopes. */
        private Long passoutYear;
        private String scope;
    }

    // ── Statistics / analytics ────────────────────────────────────────────────

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Stats {
        private long total;
        private long placed;
        private long multipleOffers;
        private long activeApplicants;
        private long notSelected;
        private long notApplied;
        private long unplaced;
        /** Students assigned to at least one drive. */
        private long eligible;

        // ── Pipeline breakdown (added for the TPO dashboard; additive, existing fields unchanged) ──
        // Each student is counted once, at the furthest stage reached:
        //   placed + awaitingResult + appliedOnly + notSelected + notApplied == total
        /** No offer, at least one SHORTLISTED application. */
        private long awaitingResult;
        /** No offer, nothing shortlisted, at least one APPLIED application. */
        private long appliedOnly;
        /** Sum of APPROVED applications across the selection (one student may hold several). */
        private long totalOffers;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BranchRow {
        private String branch;
        private long total;
        private long eligible;
        private long placed;
        private long unplaced;
        private double placementPercent;
    }

    // ── Profile ───────────────────────────────────────────────────────────────

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RoundItem {
        private String round;
        private String status;
        private String remarks;
        private String decidedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ApplicationItem {
        private Long applicationId;
        private Long driveId;
        private String company;
        private String role;
        private String driveType;
        private Double lpa;
        private String appliedDate;
        private String status;
        private String updatedAt;
        private List<RoundItem> rounds;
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
        private String lastDate;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TimelineEvent {
        private String at;      // ISO date-time
        private String type;    // APPLIED | ROUND | OFFER | REJECTED | CGPA
        private String title;
        private String detail;
    }

    /** Personal identifiers such as Aadhaar, religion and date of birth are deliberately not included. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Profile {
        private String regdno;
        private String name;
        private String gender;
        private String email;
        private String phone;
        private String course;
        private String branch;
        private String admissionYear;
        private Long passoutYear;
        private Long currentYear;
        private String studentStatus;
        private String collegeName;

        private Double cgpa;
        private String cgpaUpdatedAt;
        private Double tenthPercentage;
        private Double twelfthPercentage;
        private Double diplomaPercentage;
        private Double graduationPercentage;

        private String placementStatus;
        private long totalApplications;
        private long offers;
        private long eligibleDrives;

        private List<ApplicationItem> applications;
        private List<UpcomingDrive> upcomingDrives;
        private List<TimelineEvent> timeline;
    }

    // ── CGPA refresh ──────────────────────────────────────────────────────────

    @Data
    @NoArgsConstructor
    public static class CgpaRefreshRequest {
        /** Explicit students (selected rows). */
        private List<String> regdnos;
        /** Or a whole batch. One of the two is required. */
        private Long passoutYear;
        /** Optional extra narrowing when refreshing a batch. */
        private String branch;
        /** Alternative to regdnos: a selection the server re-evaluates (supports "all matching"). */
        private StudentSelection selection;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CgpaFailure {
        private String regdno;
        private String reason;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CgpaJob {
        private String id;
        private String scopeLabel;
        /** RUNNING | COMPLETED */
        private String status;
        private int total;
        private int processed;
        private int success;
        private int failed;
        private String requestedBy;
        private String startedAt;
        private String finishedAt;
        @Builder.Default
        private List<CgpaFailure> failures = new ArrayList<>();
    }

    // ── Assign to drive ───────────────────────────────────────────────────────

    @Data
    @NoArgsConstructor
    public static class AssignRequest {
        private Long driveId;
        private List<String> regdnos;
        /** Alternative to regdnos: a selection the server re-evaluates (supports "all matching"). */
        private StudentSelection selection;
    }

    // ── Selection (picked students, or every student matching the filters) ─────

    /**
     * Either an explicit list of students (selectAllMatching = false, regdnos), or every student
     * matching {@code filters} at the time of the request minus {@code excludedRegdnos}.
     * The server always re-runs the filters; the browser never loads the full list.
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class StudentSelection {
        private boolean selectAllMatching;
        private List<String> regdnos;
        private StudentFilter filters;
        private List<String> excludedRegdnos;
    }

    /** What an export with resumes will contain. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ResumeExportSummary {
        private int students;
        private int withResume;
        private long resumeBytes;
        /** "Name (registration number)" of each student whose resume is missing */
        private List<String> withoutResume;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SelectionSummary {
        private long count;
        /** Email addresses on record for the selected students (distinct, non-empty). */
        private List<String> emails;
        private long withoutEmail;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AssignSkip {
        private String regdno;
        private String reason;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AssignResult {
        private Long driveId;
        private String company;
        private int requested;
        private int assigned;
        private List<AssignSkip> skipped;
    }
}
