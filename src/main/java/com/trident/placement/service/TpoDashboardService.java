package com.trident.placement.service;

import com.trident.placement.dto.tpo.TpoDashboardDtos.ActionCenter;
import com.trident.placement.dto.tpo.TpoDashboardDtos.ActivityEvent;
import com.trident.placement.dto.tpo.TpoDashboardDtos.ActivityFeed;
import com.trident.placement.dto.tpo.TpoDashboardDtos.DriveAction;
import com.trident.placement.dto.tpo.TpoDashboardDtos.DriveSummary;
import com.trident.placement.dto.tpo.TpoDashboardDtos.RecentDrive;
import com.trident.placement.dto.tpo.TpoDashboardDtos.RecentDrives;
import com.trident.placement.dto.tpo.TpoDashboardDtos.StudentFollowUp;
import com.trident.placement.repository.AdminDriveRepository;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.util.BatchYearResolver;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only aggregates for the redesigned TPO dashboard.
 *
 * Batch = STUDENT.DEGREE_YOP. When no year is requested the active placement batch
 * (BatchYearResolver, the same rule Student Management uses) is used.
 *
 * Drives are not reliably tied to a batch, so a drive is "relevant to the batch" when
 * DRIVES.PASSOUT_YEAR equals the batch, is empty, or at least one batch student is assigned
 * to it or applied to it. Every count on a drive is restricted to that batch's students.
 *
 * Only real rows are read (DRIVES, DRIVE_JD, eligible_drives, applications, round_shortlist,
 * shortlist_notifications, admins, STUDENT, student_cgpa). No new tables, nothing written.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TpoDashboardService {

    private static final int DEADLINE_WINDOW_DAYS = 7;
    private static final int RECENT_DRIVES_DEFAULT = 6;
    private static final int RECENT_DRIVES_MAX = 20;
    private static final int ACTIVITY_DAYS_DEFAULT = 30;
    private static final int ACTIVITY_DAYS_MAX = 180;
    private static final int ACTIVITY_LIMIT_DEFAULT = 25;
    private static final int ACTIVITY_LIMIT_MAX = 100;

    /** Batch students only. */
    private static final String BATCH_STUDENT = "JOIN STUDENT s ON s.REGDNO = ap.regdno AND s.DEGREE_YOP = :yop";

    /** One row per drive relevant to the batch, newest first, with batch-scoped counts. */
    /**
     * The newest drives of the batch (same column layout as DRIVE_OVERVIEW_SQL),
     * with counts over each drive's full applicant pool. Used by the "Recent placement drives" card.
     * ROWNUM over an ordered subquery, because the college database does not support FETCH FIRST.
     */
    private static final String RECENT_DRIVES_SQL = """
            SELECT * FROM (
            SELECT d.ID, d.COMPANY_NAME, d.JOB_ROLE, d.DRIVE_TYPE, d.LPA_PACKAGE, d.STATUS, d.LAST_DATE,
                   d.CREATED_AT, d.PASSOUT_YEAR,
                   CASE WHEN EXISTS (SELECT 1 FROM DRIVE_JD j WHERE j.DRIVE_ID = d.ID) THEN 1 ELSE 0 END AS has_jd,
                   CASE WHEN NVL(el.assigned, 0) > 0 THEN 1 ELSE 0 END AS any_assigned,
                   NVL(el.assigned, 0) AS assigned_cnt, 0 AS not_applied_cnt,
                   NVL(bc.apps, 0) AS apps_cnt, NVL(bc.shortlisted, 0) AS shortlisted_cnt,
                   NVL(bc.selected, 0) AS selected_cnt, NVL(bc.rejected, 0) AS rejected_cnt,
                   0 AS undecided_cnt, 0 AS pending_cnt
            FROM DRIVES d
            LEFT JOIN (
                SELECT ap.drive_id AS drive_id,
                       COUNT(*) AS apps,
                       SUM(CASE WHEN ap.status = 'SHORTLISTED' THEN 1 ELSE 0 END) AS shortlisted,
                       SUM(CASE WHEN ap.status = 'APPROVED' THEN 1 ELSE 0 END) AS selected,
                       SUM(CASE WHEN ap.status = 'REJECTED' THEN 1 ELSE 0 END) AS rejected
                FROM applications ap
                GROUP BY ap.drive_id
            ) bc ON bc.drive_id = d.ID
            LEFT JOIN (
                SELECT ed.drive_id AS drive_id, COUNT(*) AS assigned
                FROM eligible_drives ed
                GROUP BY ed.drive_id
            ) el ON el.drive_id = d.ID
            WHERE """ + " " + AdminDriveRepository.FOR_BATCH + """
            ORDER BY d.CREATED_AT DESC NULLS LAST, d.ID DESC
            ) WHERE ROWNUM <= :max
            """;

    private static final String DRIVE_OVERVIEW_SQL = """
            SELECT d.ID, d.COMPANY_NAME, d.JOB_ROLE, d.DRIVE_TYPE, d.LPA_PACKAGE, d.STATUS, d.LAST_DATE,
                   d.CREATED_AT, d.PASSOUT_YEAR,
                   CASE WHEN EXISTS (SELECT 1 FROM DRIVE_JD j WHERE j.DRIVE_ID = d.ID) THEN 1 ELSE 0 END AS has_jd,
                   CASE WHEN EXISTS (SELECT 1 FROM eligible_drives x WHERE x.drive_id = d.ID) THEN 1 ELSE 0 END AS any_assigned,
                   NVL(el.assigned, 0), NVL(el.not_applied, 0),
                   NVL(bc.apps, 0), NVL(bc.shortlisted, 0), NVL(bc.selected, 0), NVL(bc.rejected, 0),
                   NVL(bc.undecided, 0), NVL(pr.pending, 0)
            FROM DRIVES d
            LEFT JOIN (
                SELECT ap.drive_id AS drive_id,
                       COUNT(*) AS apps,
                       SUM(CASE WHEN ap.status = 'SHORTLISTED' THEN 1 ELSE 0 END) AS shortlisted,
                       SUM(CASE WHEN ap.status = 'APPROVED' THEN 1 ELSE 0 END) AS selected,
                       SUM(CASE WHEN ap.status = 'REJECTED' THEN 1 ELSE 0 END) AS rejected,
                       SUM(CASE WHEN ap.status IN ('APPLIED', 'SHORTLISTED') THEN 1 ELSE 0 END) AS undecided
                FROM applications ap
                JOIN STUDENT s ON s.REGDNO = ap.regdno AND s.DEGREE_YOP = :yop
                GROUP BY ap.drive_id
            ) bc ON bc.drive_id = d.ID
            LEFT JOIN (
                SELECT ed.drive_id AS drive_id,
                       COUNT(*) AS assigned,
                       SUM(CASE WHEN NOT EXISTS (SELECT 1 FROM applications a2
                                                 WHERE a2.regdno = ed.regdno AND a2.drive_id = ed.drive_id)
                                THEN 1 ELSE 0 END) AS not_applied
                FROM eligible_drives ed
                JOIN STUDENT s ON s.REGDNO = ed.regdno AND s.DEGREE_YOP = :yop
                GROUP BY ed.drive_id
            ) el ON el.drive_id = d.ID
            LEFT JOIN (
                SELECT rs.drive_id AS drive_id, COUNT(*) AS pending
                FROM round_shortlist rs
                JOIN applications ap ON ap.id = rs.application_id
                JOIN STUDENT s ON s.REGDNO = ap.regdno AND s.DEGREE_YOP = :yop
                WHERE rs.status = 'PENDING'
                GROUP BY rs.drive_id
            ) pr ON pr.drive_id = d.ID
            WHERE d.PASSOUT_YEAR = :yop OR d.PASSOUT_YEAR IS NULL
               OR NVL(el.assigned, 0) > 0 OR NVL(bc.apps, 0) > 0
            ORDER BY d.CREATED_AT DESC NULLS LAST, d.ID DESC
            """;

    @PersistenceContext
    private EntityManager em;

    private final StudentRepository studentRepository;

    // ══════════════════════════════════════════════════════════════════════════
    // Drive summary (used by the "Open drives" KPI)
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public DriveSummary getDriveSummary(Long passoutYear) {
        Map<String, Object> p = new LinkedHashMap<>();
        if (passoutYear != null) p.put("yop", passoutYear);
        List<Object[]> r = rows("""
                SELECT SUM(CASE WHEN STATUS = 'OPEN' AND LAST_DATE >= TRUNC(SYSDATE) THEN 1 ELSE 0 END),
                       SUM(CASE WHEN STATUS = 'OPEN' AND LAST_DATE < TRUNC(SYSDATE) THEN 1 ELSE 0 END),
                       SUM(CASE WHEN STATUS = 'DRAFT' THEN 1 ELSE 0 END),
                       SUM(CASE WHEN STATUS = 'CLOSED' THEN 1 ELSE 0 END),
                       COUNT(*)
                FROM DRIVES d
                """ + (passoutYear == null ? "" : "WHERE " + AdminDriveRepository.FOR_BATCH), p);
        Object[] x = r.isEmpty() ? new Object[5] : r.get(0);
        return DriveSummary.builder()
                .open(num(x[0]))
                .openPastDeadline(num(x[1]))
                .draft(num(x[2]))
                .closed(num(x[3]))
                .total(num(x[4]))
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Action Center
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public ActionCenter getActionCenter(Long requestedYear) {
        Long yop = resolveYear(requestedYear);
        ActionCenter out = ActionCenter.builder().passoutYear(yop).build();
        if (yop == null) return out;

        LocalDate today = LocalDate.now();
        for (DriveRow d : driveOverview(yop)) {
            boolean draft = "DRAFT".equals(d.status);
            boolean open = "OPEN".equals(d.status);
            Long daysLeft = d.lastDate == null ? null : ChronoUnit.DAYS.between(today, d.lastDate);
            boolean deadlinePassed = daysLeft != null && daysLeft < 0;

            // 1. Incomplete drives: unpublished, or open and missing a JD / any assigned students
            List<String> issues = new ArrayList<>();
            if (draft) {
                issues.add("Not published (draft)");
                if (!d.hasJd) issues.add("No job description");
            } else if (open && !deadlinePassed) {
                if (!d.hasJd) issues.add("No job description");
                if (!d.anyAssigned) issues.add("No students assigned");
            }
            if (!issues.isEmpty()) {
                out.getIncompleteDrives().add(action(d, daysLeft, issues));
            }

            // 2. Upcoming deadlines: open drives closing within the window
            if (open && daysLeft != null && daysLeft >= 0 && daysLeft <= DEADLINE_WINDOW_DAYS) {
                out.getUpcomingDeadlines().add(action(d, daysLeft, new ArrayList<>()));
            }

            // 3. Pending results: deadline passed, batch applications or round decisions still undecided
            if (!draft && deadlinePassed && (d.undecided > 0 || d.pendingRounds > 0)) {
                List<String> why = new ArrayList<>();
                if (d.undecided > 0) why.add(d.undecided + " application(s) without a final result");
                if (d.pendingRounds > 0) why.add(d.pendingRounds + " round decision(s) pending");
                out.getPendingResults().add(action(d, daysLeft, why));
            }
        }

        out.getUpcomingDeadlines().sort(Comparator.comparing(DriveAction::getDaysLeft));
        // most overdue first
        out.getPendingResults().sort(Comparator.comparing(DriveAction::getDaysLeft));
        out.getIncompleteDrives().sort(Comparator.comparing(
                (DriveAction a) -> a.getDaysLeft() == null ? Long.MAX_VALUE : a.getDaysLeft()));

        out.setStudentFollowUps(studentFollowUps(yop));
        return out;
    }

    private List<StudentFollowUp> studentFollowUps(Long yop) {
        Map<String, Object> p = Map.of("yop", yop);

        long idle = num(single("""
                SELECT COUNT(*) FROM STUDENT s
                WHERE s.DEGREE_YOP = :yop
                  AND NOT EXISTS (SELECT 1 FROM applications ap WHERE ap.regdno = s.REGDNO)
                  AND EXISTS (SELECT 1 FROM eligible_drives ed JOIN DRIVES d ON d.ID = ed.drive_id
                              WHERE ed.regdno = s.REGDNO AND d.STATUS = 'OPEN' AND d.LAST_DATE >= TRUNC(SYSDATE))
                """, p));

        long cgpaMissing = num(single("""
                SELECT COUNT(*) FROM STUDENT s
                LEFT JOIN student_cgpa c ON c.regdno = s.REGDNO
                WHERE s.DEGREE_YOP = :yop AND c.cgpa IS NULL
                """, p));

        long rejectedEverywhere = num(single("""
                SELECT COUNT(*) FROM STUDENT s
                WHERE s.DEGREE_YOP = :yop
                  AND EXISTS (SELECT 1 FROM applications ap WHERE ap.regdno = s.REGDNO)
                  AND NOT EXISTS (SELECT 1 FROM applications ap WHERE ap.regdno = s.REGDNO
                                  AND ap.status IN ('APPLIED', 'SHORTLISTED', 'APPROVED'))
                """, p));

        List<StudentFollowUp> out = new ArrayList<>();
        out.add(StudentFollowUp.builder()
                .type("IDLE_ELIGIBLE")
                .title("Eligible but not applied")
                .description("Assigned to an open drive, yet have not applied to any drive")
                .count(idle)
                .placementStatus("NOT_APPLIED")
                .eligibility("UPCOMING")
                .build());
        out.add(StudentFollowUp.builder()
                .type("REJECTED_EVERYWHERE")
                .title("Not selected anywhere")
                .description("Applied, but every application was rejected")
                .count(rejectedEverywhere)
                .placementStatus("NOT_SELECTED")
                .build());
        out.add(StudentFollowUp.builder()
                .type("CGPA_MISSING")
                .title("CGPA not available")
                .description("No CGPA on record, so CGPA-based eligibility cannot be checked")
                .count(cgpaMissing)
                .cgpaMissing(true)
                .build());
        return out;
    }

    private DriveAction action(DriveRow d, Long daysLeft, List<String> issues) {
        return DriveAction.builder()
                .driveId(d.id)
                .company(d.company)
                .role(d.role)
                .status(d.status)
                .lastDate(d.lastDate == null ? null : d.lastDate.toString())
                .daysLeft(daysLeft)
                .issues(issues)
                .applicants(d.apps)
                .notAppliedYet(d.notApplied)
                .undecidedApplications(d.undecided)
                .pendingRoundDecisions(d.pendingRounds)
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Recent drives
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public RecentDrives getRecentDrives(Long requestedYear, Integer limit) {
        Long yop = resolveYear(requestedYear);
        RecentDrives out = RecentDrives.builder().passoutYear(yop).build();
        if (yop == null) return out;

        int max = clamp(limit, RECENT_DRIVES_DEFAULT, RECENT_DRIVES_MAX);
        LocalDate today = LocalDate.now();
        Map<String, Object> rp = new LinkedHashMap<>();
        rp.put("max", max);
        rp.put("yop", yop);
        for (Object[] r : rows(RECENT_DRIVES_SQL, rp)) {
            DriveRow d = toDriveRow(r);
            out.getDrives().add(RecentDrive.builder()
                    .driveId(d.id)
                    .company(d.company)
                    .role(d.role)
                    .driveType(d.driveType)
                    .lpa(d.lpa)
                    .status(d.status)
                    .deadlinePassed("OPEN".equals(d.status) && d.lastDate != null && d.lastDate.isBefore(today))
                    .lastDate(d.lastDate == null ? null : d.lastDate.toString())
                    .createdAt(d.createdAt == null ? null : d.createdAt.toString())
                    .drivePassoutYear(d.passoutYear)
                    .hasJobDescription(d.hasJd)
                    .assigned(d.assigned)
                    .applicants(d.apps)
                    .shortlisted(d.shortlisted)
                    .selected(d.selected)
                    .rejected(d.rejected)
                    .build());
        }
        return out;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Activity timeline (derived from timestamps that already exist)
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public ActivityFeed getActivity(Long requestedYear, Integer days, Integer limit) {
        Long yop = resolveYear(requestedYear);
        int window = clamp(days, ACTIVITY_DAYS_DEFAULT, ACTIVITY_DAYS_MAX);
        int max = clamp(limit, ACTIVITY_LIMIT_DEFAULT, ACTIVITY_LIMIT_MAX);
        ActivityFeed feed = ActivityFeed.builder().passoutYear(yop).days(window).build();
        if (yop == null) return feed;

        LocalDateTime sinceTime = LocalDate.now().minusDays(window).atStartOfDay();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("yop", yop);
        p.put("since", Timestamp.valueOf(sinceTime));
        List<ActivityEvent> events = new ArrayList<>();

        // Drives created (relevant to the batch). No author is stored on DRIVES.
        for (DriveRow d : driveOverview(yop)) {
            if (d.createdAt == null || d.createdAt.isBefore(sinceTime)) continue;
            events.add(ActivityEvent.builder()
                    .at(d.createdAt.toString())
                    .type("DRIVE_CREATED")
                    .title("Drive created: " + d.company + (d.role == null ? "" : " - " + d.role))
                    .detail("DRAFT".equals(d.status) ? "Still a draft (not published)" : "Status: " + d.status)
                    .driveId(d.id)
                    .build());
        }

        // Applications, grouped per drive per day
        for (Object[] r : rows("""
                SELECT ap.drive_id, d.COMPANY_NAME, d.JOB_ROLE, COUNT(*), MAX(ap.created_at)
                FROM applications ap
                """ + BATCH_STUDENT + """

                JOIN DRIVES d ON d.ID = ap.drive_id
                WHERE ap.created_at >= :since
                GROUP BY ap.drive_id, d.COMPANY_NAME, d.JOB_ROLE, TRUNC(ap.created_at)
                """, p)) {
            long n = num(r[3]);
            events.add(ActivityEvent.builder()
                    .at(iso(r[4]))
                    .type("APPLICATIONS")
                    .title(n + (n == 1 ? " student applied" : " students applied") + " to " + str(r[1]))
                    .detail(str(r[2]))
                    .driveId(num(r[0]))
                    .build());
        }

        // Round decisions, grouped per drive / round / day / decision-maker
        for (Object[] r : rows("""
                SELECT rs.drive_id, d.COMPANY_NAME, rs.round,
                       SUM(CASE WHEN rs.status = 'PASSED' THEN 1 ELSE 0 END),
                       SUM(CASE WHEN rs.status = 'FAILED' THEN 1 ELSE 0 END),
                       MAX(rs.decided_at), ad.name
                FROM round_shortlist rs
                JOIN applications ap ON ap.id = rs.application_id
                """ + BATCH_STUDENT + """

                JOIN DRIVES d ON d.ID = rs.drive_id
                LEFT JOIN admins ad ON ad.id = rs.updated_by_id
                WHERE rs.decided_at >= :since AND rs.status IN ('PASSED', 'FAILED')
                GROUP BY rs.drive_id, d.COMPANY_NAME, rs.round, TRUNC(rs.decided_at), ad.name
                """, p)) {
            long passed = num(r[3]);
            long failed = num(r[4]);
            events.add(ActivityEvent.builder()
                    .at(iso(r[5]))
                    .type("ROUND_RESULT")
                    .title(prettyRound(str(r[2])) + " results recorded for " + str(r[1]))
                    .detail(passed + " passed, " + failed + " not cleared")
                    .actor(str(r[6]))
                    .driveId(num(r[0]))
                    .build());
        }

        // Offers (APPROVED). The decision time is not stored separately: updated_at is used.
        for (Object[] r : rows("""
                SELECT ap.drive_id, d.COMPANY_NAME, d.JOB_ROLE, s.REGDNO, s.NAME, ap.updated_at
                FROM applications ap
                """ + BATCH_STUDENT + """

                JOIN DRIVES d ON d.ID = ap.drive_id
                WHERE ap.status = 'APPROVED' AND ap.updated_at >= :since
                """, p)) {
            events.add(ActivityEvent.builder()
                    .at(iso(r[5]))
                    .type("OFFER")
                    .title((r[4] == null ? str(r[3]) : str(r[4])) + " selected by " + str(r[1]))
                    .detail((r[2] == null ? "" : str(r[2]) + " · ") + "time of the application's last update")
                    .driveId(num(r[0]))
                    .regdno(str(r[3]))
                    .build());
        }

        // Result notifications sent to students, grouped per drive / round / day
        for (Object[] r : rows("""
                SELECT ap.drive_id, d.COMPANY_NAME, sn.round, COUNT(*), MAX(sn.sent_at)
                FROM shortlist_notifications sn
                JOIN applications ap ON ap.id = sn.application_id
                """ + BATCH_STUDENT + """

                JOIN DRIVES d ON d.ID = ap.drive_id
                WHERE sn.sent_at >= :since
                GROUP BY ap.drive_id, d.COMPANY_NAME, sn.round, TRUNC(sn.sent_at)
                """, p)) {
            long n = num(r[3]);
            events.add(ActivityEvent.builder()
                    .at(iso(r[4]))
                    .type("NOTIFICATION")
                    .title(prettyRound(str(r[2])) + " results sent to " + n + (n == 1 ? " student" : " students"))
                    .detail(str(r[1]))
                    .driveId(num(r[0]))
                    .build());
        }

        events.removeIf(e -> e.getAt() == null);
        events.sort(Comparator.comparing(ActivityEvent::getAt).reversed());
        feed.setEvents(events.size() > max ? new ArrayList<>(events.subList(0, max)) : events);
        return feed;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Shared drive overview
    // ══════════════════════════════════════════════════════════════════════════

    private static class DriveRow {
        Long id;
        String company;
        String role;
        String driveType;
        Double lpa;
        String status;
        LocalDate lastDate;
        LocalDateTime createdAt;
        Long passoutYear;
        boolean hasJd;
        boolean anyAssigned;
        long assigned;
        long notApplied;
        long apps;
        long shortlisted;
        long selected;
        long rejected;
        long undecided;
        long pendingRounds;
    }

    private List<DriveRow> driveOverview(Long yop) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("yop", yop);
        List<DriveRow> out = new ArrayList<>();
        for (Object[] r : rows(DRIVE_OVERVIEW_SQL, p)) {
            out.add(toDriveRow(r));
        }
        return out;
    }

    private static DriveRow toDriveRow(Object[] r) {
        DriveRow d = new DriveRow();
        d.id = num(r[0]);
        d.company = str(r[1]);
        d.role = str(r[2]);
        d.driveType = str(r[3]);
        d.lpa = r[4] == null ? null : ((Number) r[4]).doubleValue();
        d.status = str(r[5]);
        d.lastDate = toDate(r[6]);
        d.createdAt = toDateTime(r[7]);
        d.passoutYear = r[8] == null ? null : num(r[8]);
        d.hasJd = num(r[9]) > 0;
        d.anyAssigned = num(r[10]) > 0;
        d.assigned = num(r[11]);
        d.notApplied = num(r[12]);
        d.apps = num(r[13]);
        d.shortlisted = num(r[14]);
        d.selected = num(r[15]);
        d.rejected = num(r[16]);
        d.undecided = num(r[17]);
        d.pendingRounds = num(r[18]);
        return d;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Helpers
    // ══════════════════════════════════════════════════════════════════════════

    private Long resolveYear(Long requested) {
        if (requested != null) return requested;
        return BatchYearResolver.resolveActiveYear(studentRepository.findDistinctDegreeYops());
    }

    private static int clamp(Integer v, int dflt, int max) {
        if (v == null || v <= 0) return dflt;
        return Math.min(v, max);
    }

    private static String prettyRound(String round) {
        if (round == null || round.isBlank()) return "Round";
        String s = round.replace('_', ' ').toLowerCase();
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> rows(String sql, Map<String, Object> params) {
        Query q = em.createNativeQuery(sql);
        for (Map.Entry<String, Object> e : params.entrySet()) q.setParameter(e.getKey(), e.getValue());
        List<Object> raw = q.getResultList();
        List<Object[]> out = new ArrayList<>();
        for (Object o : raw) out.add(o instanceof Object[] ? (Object[]) o : new Object[]{o});
        return out;
    }

    private Object single(String sql, Map<String, Object> params) {
        Query q = em.createNativeQuery(sql);
        for (Map.Entry<String, Object> e : params.entrySet()) q.setParameter(e.getKey(), e.getValue());
        return q.getSingleResult();
    }

    private static long num(Object o) {
        return o == null ? 0L : ((Number) o).longValue();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static LocalDate toDate(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDate) return (LocalDate) o;
        if (o instanceof LocalDateTime) return ((LocalDateTime) o).toLocalDate();
        if (o instanceof Timestamp) return ((Timestamp) o).toLocalDateTime().toLocalDate();
        if (o instanceof java.sql.Date) return ((java.sql.Date) o).toLocalDate();
        if (o instanceof java.util.Date) return new Timestamp(((java.util.Date) o).getTime()).toLocalDateTime().toLocalDate();
        return LocalDate.parse(o.toString().substring(0, 10));
    }

    private static LocalDateTime toDateTime(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDateTime) return (LocalDateTime) o;
        if (o instanceof Timestamp) return ((Timestamp) o).toLocalDateTime();
        if (o instanceof LocalDate) return ((LocalDate) o).atStartOfDay();
        if (o instanceof java.sql.Date) return ((java.sql.Date) o).toLocalDate().atStartOfDay();
        if (o instanceof java.util.Date) return new Timestamp(((java.util.Date) o).getTime()).toLocalDateTime();
        return LocalDateTime.parse(o.toString().replace(' ', 'T'));
    }

    private static String iso(Object o) {
        LocalDateTime t = toDateTime(o);
        return t == null ? null : t.toString();
    }
}
