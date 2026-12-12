package com.trident.placement.dto.tpo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Response for GET /api/tpo/analytics
 *
 * Mirrors the figures a placement cell is normally asked to report
 * (branch-wise placement %, highest / average / median package, company-wise offers).
 *
 * Package statistics are computed per PLACED STUDENT using the highest LPA among
 * that student's APPROVED applications. LPA values are null when no package data exists.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TpoAnalyticsResponse {

    private Long passoutYear;
    private List<Long> availableYears;

    private Overview overview;
    private List<BranchRow> branches;
    private List<CompanyRow> companies;
    private List<BucketRow> packageDistribution;
    private List<MonthRow> monthlyTrend;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Overview {
        private long cohortSize;
        private long registeredStudents;
        private long placedStudents;
        private long totalOffers;
        private double placementPercent;
        private Double highestLpa;
        private Double averageLpa;
        private Double medianLpa;
        private Double lowestLpa;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BranchRow {
        private String branch;
        private String course;
        private long eligible;
        private long registered;
        private long placed;
        private double placementPercent;
        private Double highestLpa;
        private Double averageLpa;
        private Double medianLpa;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CompanyRow {
        private String company;
        private long drives;
        private long applicants;
        private long shortlisted;
        private long offers;
        private long rejected;
        private Double highestLpa;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BucketRow {
        private String label;
        private long count;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MonthRow {
        private String month;      // yyyy-MM
        private long applications;
        private long offers;
    }
}
