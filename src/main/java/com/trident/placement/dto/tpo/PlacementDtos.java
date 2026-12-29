package com.trident.placement.dto.tpo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Placed Students (/api/tpo/placements). One placement = one APPROVED application, plus the
 * offer recorded for it. offerStatus is null while no offer has been recorded.
 */
public final class PlacementDtos {

    private PlacementDtos() {
    }

    @Data
    public static class PlacementFilter {
        /** BATCH (default) | ALUMNI | ALL | UNASSIGNED */
        private String scope;
        private Long passoutYear;
        private String branch;
        /** NOT_RECORDED | RECEIVED | PENDING_RESPONSE | ACCEPTED | DECLINED | WITHDRAWN */
        private String offerStatus;
        /** PENDING | JOINED | DELAYED | DID_NOT_JOIN (accepted offers only) */
        private String joiningStatus;
        /** CONFIRMED | UNVERIFIED | FOLLOW_UP_DUE | JOINING_OVERDUE | MULTIPLE_OFFERS */
        private String view;
        private String q;
        private String sort;
        private String dir;
        private int page = 0;
        private int size = 20;
    }

    @Data
    @Builder
    public static class PlacementRow {
        private Long applicationId;
        private String regdno;
        private String name;
        private String email;
        private Long passoutYear;
        private String branch;
        private String company;
        private String role;
        private Double annualCtc;
        /** true = the package comes from the drive, not from a recorded offer */
        private boolean ctcFromDrive;
        private String offerStatus;
        private boolean verified;
        /** The student's one accepted offer */
        private boolean finalOffer;
        /** Selections this student holds in total */
        private long offerCount;
        private String expectedJoiningDate;
        /** null until the offer is accepted */
        private String joiningStatus;
        private String followUpDate;
        private boolean followUpDue;
        private boolean joiningOverdue;
    }

    /** Counts for the batch, ignoring the other filters. */
    @Data
    @Builder
    public static class PlacementSummary {
        private long placedStudents;
        private long selections;
        private long notRecorded;
        private long confirmed;
        private long unverified;
        private long joined;
        private long followUpDue;
        private long joiningOverdue;
        private List<String> branches;
    }

    @Data
    @Builder
    public static class PlacementPage {
        private List<PlacementRow> content;
        private int page;
        private int size;
        private long totalElements;
        private int totalPages;
        private Long passoutYear;
        private PlacementSummary summary;
    }

    @Data
    @Builder
    public static class PlacementDetail {
        private Long applicationId;
        private String regdno;
        private String name;
        private String email;
        private String phone;
        private Long passoutYear;
        private String branch;
        private String course;
        private Long driveId;
        private String company;
        private String role;
        private String driveType;
        private Double driveCtc;
        /** Values from the drive, offered as a starting point when recording the offer. */
        private OfferDefaults defaults;
        /** null while no offer has been recorded */
        private OfferView offer;
        private List<DocumentView> documents;
        private List<AuditView> history;
        /** The student's other selections */
        private List<OtherOffer> otherOffers;
        private List<String> employmentTypes;
        private long maxFileBytes;
    }

    @Data
    @Builder
    public static class OfferDefaults {
        private String employmentType;
        private String workLocation;
        private Double annualCtc;
        private String selectionDate;
    }

    @Data
    @Builder
    public static class OfferView {
        private Long version;
        private String offerStatus;
        private String joiningStatus;
        private boolean finalOffer;
        private boolean confirmed;
        private String employmentType;
        private String workLocation;
        private Double annualCtc;
        private String selectionDate;
        private String offerReleaseDate;
        private String responseDate;
        private String expectedJoiningDate;
        private String actualJoiningDate;
        private String followUpDate;
        private String notes;
        private String verifiedAt;
        private String verifiedBy;
        private String updatedAt;
        private String updatedBy;
        /** The student's current answer; null while undecided */
        private OfferDecision decision;
        /** Moves the server will accept from staff now; the page only offers these. */
        private List<NextStatus> nextOfferStatuses;
        private List<NextStatus> nextJoiningStatuses;
    }

    @Data
    @Builder
    public static class OfferDecision {
        private String at;
        private String by;
        /** false = entered by the placement office, before only students could decide */
        private boolean byStudent;
        private String reason;
    }

    @Data
    @Builder
    public static class NextStatus {
        private String status;
        private boolean reasonRequired;
    }

    @Data
    @Builder
    public static class DocumentView {
        private Long id;
        private String type;
        private String fileName;
        private long fileSize;
        private String verificationStatus;
        private String verificationNote;
        private String verifiedAt;
        private String verifiedBy;
        private String uploadedAt;
        private String uploadedBy;
    }

    @Data
    @Builder
    public static class AuditView {
        private String at;
        private String actor;
        private String action;
        private String field;
        private String oldValue;
        private String newValue;
        private String reason;
    }

    @Data
    @Builder
    public static class OtherOffer {
        private Long applicationId;
        private String company;
        private String role;
        private Double annualCtc;
        private String offerStatus;
        private boolean finalOffer;
    }

    // ── requests ─────────────────────────────────────────────────────────────

    /** Records the offer (first save) or updates its details. version is null on the first save. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class OfferDetailsRequest {
        private Long version;
        private String employmentType;
        private String workLocation;
        private BigDecimal annualCtc;
        private LocalDate selectionDate;
        private LocalDate offerReleaseDate;
        private LocalDate expectedJoiningDate;
        private LocalDate followUpDate;
        private String notes;
    }

    /** date = actual joining date (joined) or new expected date (delayed). */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class StatusRequest {
        private Long version;
        private String status;
        private LocalDate date;
        private String reason;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class VerifyDocumentRequest {
        /** VERIFIED | REJECTED | PENDING (undo, offer letter only) */
        private String status;
        private String note;
    }
}
