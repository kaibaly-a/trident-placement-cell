package com.trident.placement.dto.student;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Responses and requests for the student's own profile (/api/student/profile/**).
 *
 * Read-only data comes from the authoritative sources: STUDENT (ERP), STUDENT_CAREER (10th / 12th),
 * STUDENT_CGPA (BPUT). Only {@link ProfileUpdateRequest} fields and skills / documents are
 * maintained by the student. Sensitive ERP fields (Aadhaar, date of birth, religion ...) are
 * deliberately not part of this view.
 */
public final class StudentProfileDtos {

    private StudentProfileDtos() {
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProfileView {
        // identity / contact (ERP, read-only)
        private String regdno;
        private String name;
        private String email;
        private String phone;
        private String collegeName;

        // student-maintained
        private String currentLocation;
        private String linkedinUrl;
        private String githubUrl;
        private String portfolioUrl;
        private String preferredRole;

        private Academic academic;
        @Builder.Default
        private List<SkillView> skills = new ArrayList<>();
        @Builder.Default
        private List<DocumentView> documents = new ArrayList<>();
        /** Id of the active profile photo, or null. Fetch it through GET /photo. */
        private Long photoDocumentId;
        private Completion completion;
        private Limits limits;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Academic {
        private String degree;
        private String branch;
        /** Admission year (ERP ADMISSIONYEAR). */
        private String admissionYear;
        /** Graduation / passing-out year (ERP DEGREE_YOP). */
        private Long graduationYear;
        private Long currentYear;
        private Double cgpa;
        /** When STUDENT_CGPA was last written by a BPUT fetch; null when never fetched. */
        private String cgpaUpdatedAt;
        private Double tenthPercentage;
        private Long tenthYear;
        private Double twelfthPercentage;
        private Long twelfthYear;
        private Double diplomaPercentage;
        private Long diplomaYear;
        /** Not available in any database table yet: always null (shown as N/A). */
        private String tenthBoard;
        private String twelfthBoard;
        private Integer totalBacklogs;
        private Integer activeBacklogs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillView {
        private Long id;
        private String name;
        /** TECHNICAL | SOFT */
        private String category;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DocumentView {
        private Long id;
        /** RESUME | PROFILE_PHOTO | CERTIFICATE */
        private String type;
        private String title;
        private String fileName;
        private String contentType;
        private long size;
        private String uploadedAt;
        private boolean canDelete;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Completion {
        private int percent;
        @Builder.Default
        private List<CompletionItem> items = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CompletionItem {
        private String key;
        private String label;
        private int weight;
        private boolean done;
        /** false when the data comes from the college records (the student cannot add it here). */
        private boolean studentCanFix;
        private String hint;
    }

    /** Upload limits, so the page can check a file before sending it. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Limits {
        private long maxPdfBytes;
        private long maxPhotoBytes;
        private int maxCertificates;
        private int maxSkills;
        private boolean canDeleteResume;
        private boolean canDeleteCertificates;
        private boolean canDeletePhoto;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProfileUpdateRequest {
        private String currentLocation;
        private String linkedinUrl;
        private String githubUrl;
        private String portfolioUrl;
        private String preferredRole;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillRequest {
        private String name;
        /** TECHNICAL | SOFT */
        private String category;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CgpaRefreshResult {
        /** UPDATED | NO_RESULT | TIMEOUT | TOO_SOON */
        private String status;
        private String message;
        private ProfileView profile;
    }
}
