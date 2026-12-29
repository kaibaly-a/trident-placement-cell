package com.trident.placement.dto.student;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * The signed-in student's own offers (/api/student/offers). Internal TPO data (notes, follow-up
 * date, staff names, history) is deliberately not part of these types.
 */
public final class StudentOfferDtos {

    private StudentOfferDtos() {
    }

    @Data
    @Builder
    public static class StudentOffers {
        private List<StudentOffer> offers;
        private long maxFileBytes;
    }

    @Data
    @Builder
    public static class StudentOffer {
        private Long applicationId;
        private String company;
        private String role;
        /** PREPARING (not released yet) | PENDING_RESPONSE | ACCEPTED | DECLINED | WITHDRAWN */
        private String status;
        private Long version;
        private boolean confirmed;
        /** Set only once the offer is accepted */
        private String joiningStatus;
        // Details are null while PREPARING.
        private String employmentType;
        private String workLocation;
        private Double annualCtc;
        private String offerReleaseDate;
        private String responseDate;
        /** When the current answer was recorded; null while undecided */
        private String decidedAt;
        /** false for answers the placement office entered before students answered for themselves */
        private boolean decidedByMe;
        private String expectedJoiningDate;
        private String actualJoiningDate;
        private boolean canRespond;
        private boolean canUploadLetter;
        private OfferLetter letter;
    }

    @Data
    @Builder
    public static class OfferLetter {
        private Long id;
        private String fileName;
        private long fileSize;
        private String uploadedAt;
        private boolean uploadedByMe;
        private String verificationStatus;
        private String verifiedAt;
        /** Why it was rejected; null otherwise */
        private String rejectionReason;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OfferResponseRequest {
        private Long version;
        private Boolean accepted;
        /** Required when declining */
        private String reason;
    }
}
