package com.trident.placement.service;

import com.trident.placement.dto.tpo.TpoAnalyticsResponse;
import com.trident.placement.dto.tpo.TpoDashboardResponse;
import com.trident.placement.dto.tpo.UnplacedStudentDTO;
import com.trident.placement.dto.tpo.UnplacedStudentsResponse;
import com.trident.placement.entity.Application;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentCgpa;
import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.enums.DriveStatus;
import com.trident.placement.repository.AdminApplicationRepository;
import com.trident.placement.repository.AdminDriveRepository;
import com.trident.placement.repository.StudentCgpaRepository;
import com.trident.placement.repository.StudentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Read-only placement intelligence for the TPO portal.
 *
 * Definitions (kept identical across dashboard, analytics and the unplaced tracker):
 *   cohort  = students of one graduating batch  (STUDENT.DEGREE_YOP = passout year)
 *   placed  = cohort student with at least one APPROVED application
 *   package = highest drive LPA among that student's APPROVED applications
 *
 * All aggregation is done in Java on top of queries that already exist
 * (AdminApplicationRepository.findAllWithDrive, AdminDriveRepository.findAll, ...),
 * so this service adds no new SQL against the Oracle schema.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TpoAnalyticsService {

    private static final int IN_CLAUSE_CHUNK = 500;          // Oracle allows max 1000 items in IN (...)
    private static final int ALERT_LIMIT = 8;
    private static final int TREND_MONTHS = 12;
    private static final int STALE_SHORTLIST_DAYS = 60;      // ignore very old drives in "needs shortlisting"

    private final StudentRepository studentRepository;
    private final AdminApplicationRepository adminApplicationRepository;
    private final AdminDriveRepository adminDriveRepository;
    private final StudentCgpaRepository studentCgpaRepository;

    // ══════════════════════════════════════════════════════════════════════════
    // Public API
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public TpoDashboardResponse getDashboard(Long requestedYear) {
        Cohort c = loadCohort(requestedYear);
        Map<String, Outcome> outcomes = buildOutcomes(c);
        LocalDate today = LocalDate.now();

        long cohortSize = c.students.size();
        long registered = outcomes.size();
        long placed = outcomes.values().stream().filter(o -> o.offers > 0).count();

        // Application status counts (cohort only)
        long applied = 0, shortlisted = 0, approved = 0, rejected = 0;
        for (Application a : c.cohortApps) {
            ApplicationStatus st = a.getStatus();
            if (st == ApplicationStatus.APPLIED) applied++;
            else if (st == ApplicationStatus.SHORTLISTED) shortlisted++;
            else if (st == ApplicationStatus.APPROVED) approved++;
            else if (st == ApplicationStatus.REJECTED) rejected++;
        }

        // Drive counts (portal-wide)
        long draft = 0, open = 0, closed = 0;
        for (Drive d : c.drives) {
            if (d.getStatus() == DriveStatus.DRAFT) {
                draft++;
            } else if (d.getStatus() == DriveStatus.CLOSED
                    || (d.getLastDate() != null && d.getLastDate().isBefore(today))) {
                closed++;
            } else {
                open++;
            }
        }

        // Per-drive application counts across ALL batches: [total, pending(APPLIED)]
        Map<Long, long[]> perDrive = new HashMap<>();
        for (Application a : c.allApps) {
            Drive d = a.getDrive();
            if (d == null) continue;
            long[] arr = perDrive.computeIfAbsent(d.getId(), k -> new long[2]);
            arr[0]++;
            if (a.getStatus() == ApplicationStatus.APPLIED) arr[1]++;
        }

        List<TpoDashboardResponse.Alert> alerts = buildAlerts(c.drives, perDrive, today);
        List<TpoDashboardResponse.UpcomingDrive> upcoming = buildUpcoming(c.drives, perDrive, today);

        List<TpoDashboardResponse.BranchStat> branchStats = new ArrayList<>();
        for (TpoAnalyticsResponse.BranchRow row : buildBranchRows(c, outcomes)) {
            branchStats.add(TpoDashboardResponse.BranchStat.builder()
                    .branch(row.getBranch())
                    .eligible(row.getEligible())
                    .placed(row.getPlaced())
                    .placementPercent(row.getPlacementPercent())
                    .build());
        }
        if (branchStats.size() > 8) {
            branchStats = new ArrayList<>(branchStats.subList(0, 8));
        }

        return TpoDashboardResponse.builder()
                .passoutYear(c.passoutYear)
                .availableYears(c.availableYears)
                .cohortSize(cohortSize)
                .registeredStudents(registered)
                .placedStudents(placed)
                .unplacedStudents(cohortSize - placed)
                .placementPercent(pct(placed, cohortSize))
                .totalDrives(c.drives.size())
                .openDrives(open)
                .draftDrives(draft)
                .closedDrives(closed)
                .totalApplications(c.cohortApps.size())
                .appliedCount(applied)
                .shortlistedCount(shortlisted)
                .approvedCount(approved)
                .rejectedCount(rejected)
                .alerts(alerts)
                .upcomingDrives(upcoming)
                .branchStats(branchStats)
                .build();
    }

    @Transactional(readOnly = true)
    public TpoAnalyticsResponse getAnalytics(Long requestedYear) {
        Cohort c = loadCohort(requestedYear);
        Map<String, Outcome> outcomes = buildOutcomes(c);

        long cohortSize = c.students.size();
        long registered = outcomes.size();
        long placed = 0;
        long totalOffers = 0;
        List<Double> packages = new ArrayList<>();
        for (Outcome o : outcomes.values()) {
            if (o.offers > 0) {
                placed++;
                totalOffers += o.offers;
                if (o.bestLpa != null) packages.add(o.bestLpa.doubleValue());
            }
        }
        LpaStats stats = lpaStats(packages);

        TpoAnalyticsResponse.Overview overview = TpoAnalyticsResponse.Overview.builder()
                .cohortSize(cohortSize)
                .registeredStudents(registered)
                .placedStudents(placed)
                .totalOffers(totalOffers)
                .placementPercent(pct(placed, cohortSize))
                .highestLpa(stats.highest)
                .averageLpa(stats.average)
                .medianLpa(stats.median)
                .lowestLpa(stats.lowest)
                .build();

        return TpoAnalyticsResponse.builder()
                .passoutYear(c.passoutYear)
                .availableYears(c.availableYears)
                .overview(overview)
                .branches(buildBranchRows(c, outcomes))
                .companies(buildCompanyRows(c))
                .packageDistribution(buildPackageBuckets(packages))
                .monthlyTrend(buildMonthlyTrend(c))
                .build();
    }

    @Transactional(readOnly = true)
    public UnplacedStudentsResponse getUnplacedStudents(Long requestedYear) {
        Cohort c = loadCohort(requestedYear);
        Map<String, Outcome> outcomes = buildOutcomes(c);

        List<Student> unplaced = new ArrayList<>();
        for (Student s : c.students) {
            Outcome o = outcomes.get(s.getRegdno());
            if (o == null || o.offers == 0) unplaced.add(s);
        }

        List<String> regdnos = unplaced.stream().map(Student::getRegdno).collect(Collectors.toList());
        Map<String, BigDecimal> cgpaByRegdno = loadCgpa(regdnos);

        List<UnplacedStudentDTO> rows = new ArrayList<>();
        for (Student s : unplaced) {
            Outcome o = outcomes.get(s.getRegdno());
            String status;
            if (o == null) status = "NOT_APPLIED";
            else if (o.active > 0) status = "IN_PROCESS";
            else status = "ALL_REJECTED";

            BigDecimal cg = cgpaByRegdno.get(s.getRegdno());
            rows.add(UnplacedStudentDTO.builder()
                    .regdno(s.getRegdno())
                    .name(s.getName())
                    .email(s.getEmail())
                    .phone(s.getPhno())
                    .branch(normBranch(s.getBranchCode()))
                    .course(s.getCourse())
                    .cgpa(cg == null ? null : cg.doubleValue())
                    .totalApplications(o == null ? 0 : o.total)
                    .activeApplications(o == null ? 0 : o.active)
                    .rejectedApplications(o == null ? 0 : o.rejected)
                    .lastAppliedDate(o == null || o.lastApplied == null ? null : o.lastApplied.toString())
                    .status(status)
                    .build());
        }

        // Highest CGPA first (they are the easiest to place), unknown CGPA last, then by name
        rows.sort((x, y) -> {
            if (x.getCgpa() == null && y.getCgpa() == null) return safe(x.getName()).compareToIgnoreCase(safe(y.getName()));
            if (x.getCgpa() == null) return 1;
            if (y.getCgpa() == null) return -1;
            int byCgpa = Double.compare(y.getCgpa(), x.getCgpa());
            return byCgpa != 0 ? byCgpa : safe(x.getName()).compareToIgnoreCase(safe(y.getName()));
        });

        return UnplacedStudentsResponse.builder()
                .passoutYear(c.passoutYear)
                .availableYears(c.availableYears)
                .cohortSize(c.students.size())
                .students(rows)
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Data loading
    // ══════════════════════════════════════════════════════════════════════════

    /** Everything one request needs, loaded once. */
    private static class Cohort {
        Long passoutYear;
        List<Long> availableYears = new ArrayList<>();
        List<Student> students = new ArrayList<>();
        List<Application> allApps = new ArrayList<>();
        List<Application> cohortApps = new ArrayList<>();
        Map<String, List<Application>> appsByStudent = new HashMap<>();
        List<Drive> drives = new ArrayList<>();
    }

    /** What happened to one student across all of their applications. */
    private static class Outcome {
        int total;
        int active;      // APPLIED or SHORTLISTED
        int rejected;
        int offers;      // APPROVED
        BigDecimal bestLpa;
        LocalDate lastApplied;
    }

    private Cohort loadCohort(Long requestedYear) {
        Cohort c = new Cohort();
        c.availableYears = studentRepository.findDistinctDegreeYops();
        c.passoutYear = resolveYear(requestedYear, c.availableYears);

        if (c.passoutYear != null) {
            c.students = studentRepository.findByDegreeYop(c.passoutYear);
        }

        Set<String> cohortRegdnos = new HashSet<>();
        for (Student s : c.students) cohortRegdnos.add(s.getRegdno());

        c.allApps = adminApplicationRepository.findAllWithDrive();
        for (Application a : c.allApps) {
            if (cohortRegdnos.contains(a.getRegdno())) {
                c.cohortApps.add(a);
                c.appsByStudent.computeIfAbsent(a.getRegdno(), k -> new ArrayList<>()).add(a);
            }
        }

        c.drives = adminDriveRepository.findAll();
        return c;
    }

    /**
     * Picks the batch to show when the caller doesn't choose one:
     * the batch currently in its placement season. B.Tech batches graduate around
     * June/July, so from July onward the season belongs to NEXT year's passout batch.
     * (e.g. Dec 2026 -> batch of 2027; Mar 2026 -> batch of 2026)
     */
    private Long resolveYear(Long requested, List<Long> years) {
        if (requested != null) return requested;
        if (years == null || years.isEmpty()) return null;

        LocalDate today = LocalDate.now();
        long season = today.getMonthValue() >= 7 ? today.getYear() + 1L : today.getYear();

        // years are sorted newest first -> first one that is not in the future
        for (Long y : years) {
            if (y != null && y <= season) return y;
        }
        return years.get(years.size() - 1);
    }

    private Map<String, Outcome> buildOutcomes(Cohort c) {
        Map<String, Outcome> result = new HashMap<>();
        for (Map.Entry<String, List<Application>> e : c.appsByStudent.entrySet()) {
            Outcome o = new Outcome();
            for (Application a : e.getValue()) {
                o.total++;
                ApplicationStatus st = a.getStatus();
                if (st == ApplicationStatus.APPLIED || st == ApplicationStatus.SHORTLISTED) {
                    o.active++;
                } else if (st == ApplicationStatus.REJECTED) {
                    o.rejected++;
                } else if (st == ApplicationStatus.APPROVED) {
                    o.offers++;
                    BigDecimal lpa = a.getDrive() == null ? null : a.getDrive().getLpaPackage();
                    if (lpa != null && (o.bestLpa == null || lpa.compareTo(o.bestLpa) > 0)) {
                        o.bestLpa = lpa;
                    }
                }
                LocalDate d = a.getAppliedDate();
                if (d != null && (o.lastApplied == null || d.isAfter(o.lastApplied))) {
                    o.lastApplied = d;
                }
            }
            result.put(e.getKey(), o);
        }
        return result;
    }

    /** CGPA lookup in chunks, because Oracle rejects IN lists longer than 1000. */
    private Map<String, BigDecimal> loadCgpa(List<String> regdnos) {
        Map<String, BigDecimal> map = new HashMap<>();
        for (int i = 0; i < regdnos.size(); i += IN_CLAUSE_CHUNK) {
            List<String> chunk = new ArrayList<>(regdnos.subList(i, Math.min(i + IN_CLAUSE_CHUNK, regdnos.size())));
            for (StudentCgpa sc : studentCgpaRepository.findByRegdnoIn(chunk)) {
                map.put(sc.getRegdno(), sc.getCgpa());
            }
        }
        return map;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Dashboard pieces
    // ══════════════════════════════════════════════════════════════════════════

    private List<TpoDashboardResponse.Alert> buildAlerts(List<Drive> drives, Map<Long, long[]> perDrive, LocalDate today) {
        List<TpoDashboardResponse.Alert> alerts = new ArrayList<>();

        for (Drive d : drives) {
            long[] cnt = perDrive.getOrDefault(d.getId(), new long[2]);
            LocalDate last = d.getLastDate();

            if (d.getStatus() == DriveStatus.DRAFT) {
                alerts.add(TpoDashboardResponse.Alert.builder()
                        .type("DRAFT_PENDING")
                        .severity("info")
                        .driveId(d.getId())
                        .company(d.getCompanyName())
                        .role(d.getRole())
                        .message("Draft drive is not published yet, so students cannot see it")
                        .dueDate(last == null ? null : last.toString())
                        .count(0)
                        .build());
                continue;
            }
            if (last == null) continue;

            long daysLeft = ChronoUnit.DAYS.between(today, last);

            if (d.getStatus() == DriveStatus.OPEN && daysLeft >= 0 && daysLeft <= 7) {
                String when = daysLeft == 0 ? "Closes today" : "Closes in " + daysLeft + (daysLeft == 1 ? " day" : " days");
                alerts.add(TpoDashboardResponse.Alert.builder()
                        .type("CLOSING_SOON")
                        .severity(daysLeft <= 2 ? "warning" : "info")
                        .driveId(d.getId())
                        .company(d.getCompanyName())
                        .role(d.getRole())
                        .message(when + " - " + cnt[0] + " applicant" + (cnt[0] == 1 ? "" : "s") + " so far")
                        .dueDate(last.toString())
                        .count(cnt[0])
                        .build());
            }

            // Deadline passed recently and applications are still waiting for a decision
            if (last.isBefore(today) && last.isAfter(today.minusDays(STALE_SHORTLIST_DAYS)) && cnt[1] > 0) {
                alerts.add(TpoDashboardResponse.Alert.builder()
                        .type("NEEDS_SHORTLISTING")
                        .severity("high")
                        .driveId(d.getId())
                        .company(d.getCompanyName())
                        .role(d.getRole())
                        .message(cnt[1] + " application" + (cnt[1] == 1 ? " is" : "s are") + " waiting for a shortlisting decision")
                        .dueDate(last.toString())
                        .count(cnt[1])
                        .build());
            }
        }

        alerts.sort((x, y) -> {
            int byRank = Integer.compare(severityRank(x.getSeverity()), severityRank(y.getSeverity()));
            if (byRank != 0) return byRank;
            return safe(x.getDueDate()).compareTo(safe(y.getDueDate()));
        });

        return alerts.size() > ALERT_LIMIT ? new ArrayList<>(alerts.subList(0, ALERT_LIMIT)) : alerts;
    }

    private List<TpoDashboardResponse.UpcomingDrive> buildUpcoming(List<Drive> drives, Map<Long, long[]> perDrive, LocalDate today) {
        List<Drive> open = drives.stream()
                .filter(d -> d.getStatus() == DriveStatus.OPEN
                        && d.getLastDate() != null
                        && !d.getLastDate().isBefore(today))
                .sorted(Comparator.comparing(Drive::getLastDate))
                .limit(5)
                .collect(Collectors.toList());

        List<TpoDashboardResponse.UpcomingDrive> result = new ArrayList<>();
        for (Drive d : open) {
            long[] cnt = perDrive.getOrDefault(d.getId(), new long[2]);
            result.add(TpoDashboardResponse.UpcomingDrive.builder()
                    .driveId(d.getId())
                    .company(d.getCompanyName())
                    .role(d.getRole())
                    .lpa(d.getLpaPackage() == null ? null : d.getLpaPackage().doubleValue())
                    .lastDate(d.getLastDate().toString())
                    .daysLeft(ChronoUnit.DAYS.between(today, d.getLastDate()))
                    .applicants(cnt[0])
                    .build());
        }
        return result;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Analytics pieces
    // ══════════════════════════════════════════════════════════════════════════

    private static class BranchAcc {
        String course;
        long eligible;
        long registered;
        long placed;
        List<Double> lpas = new ArrayList<>();
    }

    private List<TpoAnalyticsResponse.BranchRow> buildBranchRows(Cohort c, Map<String, Outcome> outcomes) {
        Map<String, BranchAcc> acc = new TreeMap<>();
        for (Student s : c.students) {
            BranchAcc b = acc.computeIfAbsent(normBranch(s.getBranchCode()), k -> new BranchAcc());
            b.eligible++;
            if (b.course == null && s.getCourse() != null && !s.getCourse().isBlank()) {
                b.course = s.getCourse().trim();
            }
            Outcome o = outcomes.get(s.getRegdno());
            if (o != null) {
                b.registered++;
                if (o.offers > 0) {
                    b.placed++;
                    if (o.bestLpa != null) b.lpas.add(o.bestLpa.doubleValue());
                }
            }
        }

        List<TpoAnalyticsResponse.BranchRow> rows = new ArrayList<>();
        for (Map.Entry<String, BranchAcc> e : acc.entrySet()) {
            BranchAcc b = e.getValue();
            LpaStats st = lpaStats(b.lpas);
            rows.add(TpoAnalyticsResponse.BranchRow.builder()
                    .branch(e.getKey())
                    .course(b.course)
                    .eligible(b.eligible)
                    .registered(b.registered)
                    .placed(b.placed)
                    .placementPercent(pct(b.placed, b.eligible))
                    .highestLpa(st.highest)
                    .averageLpa(st.average)
                    .medianLpa(st.median)
                    .build());
        }
        rows.sort((x, y) -> Double.compare(y.getPlacementPercent(), x.getPlacementPercent()));
        return rows;
    }

    private static class CompanyAcc {
        String display;
        Set<Long> driveIds = new HashSet<>();
        long applicants;
        long shortlisted;
        long offers;
        long rejected;
        BigDecimal maxLpa;
    }

    private List<TpoAnalyticsResponse.CompanyRow> buildCompanyRows(Cohort c) {
        Map<String, CompanyAcc> acc = new LinkedHashMap<>();
        for (Application a : c.cohortApps) {
            Drive d = a.getDrive();
            if (d == null || d.getCompanyName() == null) continue;

            String key = d.getCompanyName().trim().toLowerCase(Locale.ROOT);
            CompanyAcc ca = acc.computeIfAbsent(key, k -> new CompanyAcc());
            if (ca.display == null) ca.display = d.getCompanyName().trim();

            ca.driveIds.add(d.getId());
            ca.applicants++;
            if (a.getStatus() == ApplicationStatus.SHORTLISTED) ca.shortlisted++;
            else if (a.getStatus() == ApplicationStatus.APPROVED) ca.offers++;
            else if (a.getStatus() == ApplicationStatus.REJECTED) ca.rejected++;

            BigDecimal lpa = d.getLpaPackage();
            if (lpa != null && (ca.maxLpa == null || lpa.compareTo(ca.maxLpa) > 0)) ca.maxLpa = lpa;
        }

        List<TpoAnalyticsResponse.CompanyRow> rows = new ArrayList<>();
        for (CompanyAcc ca : acc.values()) {
            rows.add(TpoAnalyticsResponse.CompanyRow.builder()
                    .company(ca.display)
                    .drives(ca.driveIds.size())
                    .applicants(ca.applicants)
                    .shortlisted(ca.shortlisted)
                    .offers(ca.offers)
                    .rejected(ca.rejected)
                    .highestLpa(ca.maxLpa == null ? null : ca.maxLpa.doubleValue())
                    .build());
        }
        rows.sort((x, y) -> {
            int byOffers = Long.compare(y.getOffers(), x.getOffers());
            return byOffers != 0 ? byOffers : Long.compare(y.getApplicants(), x.getApplicants());
        });
        return rows;
    }

    private List<TpoAnalyticsResponse.BucketRow> buildPackageBuckets(List<Double> packages) {
        String[] labels = {"Below 3 LPA", "3 - 5 LPA", "5 - 8 LPA", "8 - 12 LPA", "12 - 20 LPA", "20+ LPA"};
        long[] counts = new long[labels.length];
        for (double v : packages) {
            int idx;
            if (v < 3) idx = 0;
            else if (v < 5) idx = 1;
            else if (v < 8) idx = 2;
            else if (v < 12) idx = 3;
            else if (v < 20) idx = 4;
            else idx = 5;
            counts[idx]++;
        }
        List<TpoAnalyticsResponse.BucketRow> rows = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            rows.add(TpoAnalyticsResponse.BucketRow.builder().label(labels[i]).count(counts[i]).build());
        }
        return rows;
    }

    /**
     * Applications per month (by applied date) and offers per month.
     * An offer's month is the month its application was last updated to APPROVED.
     */
    private List<TpoAnalyticsResponse.MonthRow> buildMonthlyTrend(Cohort c) {
        Map<String, long[]> months = new TreeMap<>();   // "yyyy-MM" -> [applications, offers]
        for (Application a : c.cohortApps) {
            if (a.getAppliedDate() != null) {
                String key = YearMonth.from(a.getAppliedDate()).toString();
                months.computeIfAbsent(key, k -> new long[2])[0]++;
            }
            if (a.getStatus() == ApplicationStatus.APPROVED && a.getUpdatedAt() != null) {
                String key = YearMonth.from(a.getUpdatedAt()).toString();
                months.computeIfAbsent(key, k -> new long[2])[1]++;
            }
        }

        List<TpoAnalyticsResponse.MonthRow> rows = new ArrayList<>();
        for (Map.Entry<String, long[]> e : months.entrySet()) {
            rows.add(TpoAnalyticsResponse.MonthRow.builder()
                    .month(e.getKey())
                    .applications(e.getValue()[0])
                    .offers(e.getValue()[1])
                    .build());
        }
        return rows.size() > TREND_MONTHS
                ? new ArrayList<>(rows.subList(rows.size() - TREND_MONTHS, rows.size()))
                : rows;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Small helpers
    // ══════════════════════════════════════════════════════════════════════════

    private static class LpaStats {
        Double highest;
        Double average;
        Double median;
        Double lowest;
    }

    private static LpaStats lpaStats(List<Double> values) {
        LpaStats s = new LpaStats();
        if (values == null || values.isEmpty()) return s;

        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int n = sorted.size();

        double sum = 0;
        for (Double v : sorted) sum += v;

        s.lowest = round2(sorted.get(0));
        s.highest = round2(sorted.get(n - 1));
        s.average = round2(sum / n);
        s.median = round2(n % 2 == 1
                ? sorted.get(n / 2)
                : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0);
        return s;
    }

    private static String normBranch(String code) {
        if (code == null || code.isBlank()) return "UNKNOWN";
        return code.trim().toUpperCase(Locale.ROOT);
    }

    private static int severityRank(String severity) {
        if ("high".equals(severity)) return 0;
        if ("warning".equals(severity)) return 1;
        return 2;
    }

    private static String safe(String v) {
        return v == null ? "" : v;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double pct(long part, long whole) {
        return whole == 0 ? 0.0 : round2(part * 100.0 / whole);
    }
}
