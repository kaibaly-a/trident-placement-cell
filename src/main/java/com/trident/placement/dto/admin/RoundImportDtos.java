package com.trident.placement.dto.admin;

import lombok.*;

import java.util.List;

/** Bulk entry of round results: read a file, preview, apply. */
public final class RoundImportDtos {

    private RoundImportDtos() {
    }

    /** What an entered row would do. Only READY and CHANGE rows can be applied. */
    public enum Outcome {
        READY,           // no result yet
        CHANGE,          // would replace a different result
        SAME,            // already has this result
        BLANK,           // no result entered in the file
        UNKNOWN,         // no applicant of this drive matches
        DUPLICATE,       // repeats an earlier row with the same result
        CONFLICT,        // same student listed with different results
        INVALID,         // result or remarks cannot be used
        LOCKED           // a final result is recorded
    }

    /** Raw cells of a file; the TPO chooses which column is which. */
    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class SheetData {
        private List<String> sheetNames;
        private String sheet;
        /** Index in rows of the likely heading row, -1 if there seems to be none */
        private int headerRow;
        /** Blank rows are left out, so rowNumbers gives each row's number in the file */
        private List<List<String>> rows;
        private List<Integer> rowNumbers;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class InputRow {
        /** Row number shown to the TPO; also identifies the row in the answer */
        private int line;
        private String regdno;
        /** Used only when the row has no registration number */
        private String email;
        private String result;
        private String remarks;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class PreviewRequest {
        private String roundName;
        private List<InputRow> rows;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class PreviewRow {
        private int line;
        private Outcome outcome;
        /** As entered */
        private String entered;
        private String enteredResult;
        /** Null when no applicant matched */
        private Long applicationId;
        private String regdno;
        private String name;
        private String branch;
        private String currentStatus;
        private String newStatus;
        private String remarks;
        private boolean matchedByEmail;
        /** Explains a problem, or something to check on a row that can be applied */
        private String message;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ApplyItem {
        private Long applicationId;
        /** Result the TPO saw in the preview; the batch is refused if it has changed since */
        private String fromStatus;
        private String status;
        private String remarks;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ApplyRequest {
        private String roundName;
        /** True when the TPO confirmed that existing results may be replaced; missing means no */
        private Boolean replaceExisting;
        private List<ApplyItem> items;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class ApplyResult {
        private int applied;
        private int passed;
        private int failed;
        private int replaced;
    }
}
