package com.trident.placement.dto.admin;

import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Editing a drive after it was created or published. */
public final class DriveEditDtos {

    private DriveEditDtos() {
    }

    /** Everything that can be edited. Always sent whole: an empty value clears the field. */
    @Data @Builder(toBuilder = true) @NoArgsConstructor @AllArgsConstructor
    public static class Form {
        private String companyName;
        private String role;
        private String driveType;
        private BigDecimal lpaPackage;
        private LocalDate lastDate;
        /** The day the company conducts the drive; optional */
        private LocalDate driveDate;

        private BigDecimal minimumCgpa;
        private Long passoutYear;
        private BigDecimal minTenthPercent;
        private BigDecimal minTwelfthPercent;
        private BigDecimal minDiplomaPercent;
        private BigDecimal minGraduationPercent;
        /** Empty = keep the programs of a drive saved before institutions were recorded */
        private List<EligibilityDtos.ProgramSelection> eligiblePrograms;

        private String jobLocation;
        private String employmentType;
        private String workMode;
        private String vacancies;
        private String serviceAgreement;
        private String joining;
        private Boolean backlogsAllowed;
        private String aboutCompany;
        private String website;
        private String headquarters;
        private String roleOverview;
        private List<String> requiredSkills;
        private List<String> keyResponsibilities;
        private List<String> whyJoin;
        private List<Step> selectionProcess;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class Step {
        private String description;
        private boolean eliminationRound;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class State {
        private Form form;
        /** Send back when saving; the save is refused if someone else changed the drive meanwhile */
        private String version;
        private String status;
        private int applicants;
        /** Elimination rounds, from the first, that have results and must stay as they are */
        private int lockedRounds;
        /** Set when the programs were saved in the old format, without institutions */
        private List<EligibilityDtos.ProgramGroup> oldFormatPrograms;
    }

    @Data @AllArgsConstructor
    public static class Change {
        private String field;
        private String label;
        private String before;
        private String after;
    }

    @Data @AllArgsConstructor
    public static class StudentRef {
        private String regdno;
        private String name;
        private String branch;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class Preview {
        private List<Change> changes;
        /** Newly eligible: they join the drive's list and are told about the drive */
        private List<StudentRef> added;
        /** On the list, no longer eligible and have not applied: they leave the list */
        private List<StudentRef> removed;
        /** Applied but no longer eligible: they stay in the drive */
        private int applicantsKept;
        private List<String> warnings;
        /** Students who would be told about this edit */
        private int audience;
        private boolean notifyByDefault;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class SaveRequest {
        private Form form;
        private String version;
        private Boolean notifyStudents;
    }

    @Data @AllArgsConstructor
    public static class SaveResult {
        private int changes;
        private int added;
        private int removed;
        private int notified;
    }

    @Data @AllArgsConstructor
    public static class HistoryEntry {
        private String at;
        private String actor;
        private List<Change> changes;
    }
}
