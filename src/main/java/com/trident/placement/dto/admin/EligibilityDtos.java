package com.trident.placement.dto.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** Institution -> program level -> branch, as sent and received by the drive forms. */
public final class EligibilityDtos {

    private EligibilityDtos() {
    }

    /** One choice made by the TPO. No branch = the whole program level. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProgramSelection {
        @NotBlank(message = "Institution is required")
        @Size(max = 10)
        private String institution;
        @NotBlank(message = "Program level is required")
        @Size(max = 50)
        private String course;
        @Size(max = 20)
        private String branch;
    }

    /** Everything that can be chosen. defaultInstitution is null when the account has none. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Options {
        private String defaultInstitution;
        private List<InstitutionOption> institutions;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class InstitutionOption {
        private String code;
        private List<LevelOption> levels;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LevelOption {
        private String course;
        private List<BranchOption> branches;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BranchOption {
        private String code;
        private String label;
    }

    /**
     * Saved eligibility for display. institution is null for drives created before institutions
     * were recorded; course is null when such a drive did not record a course either.
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProgramGroup {
        private String institution;
        private String course;
        private List<BranchOption> branches;
        /** True when every branch of the level is included. Always false for old drives. */
        private boolean allBranches;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class InstitutionRequest {
        /** TAT, TACT or null to clear. */
        @Size(max = 10)
        private String institution;
    }
}
