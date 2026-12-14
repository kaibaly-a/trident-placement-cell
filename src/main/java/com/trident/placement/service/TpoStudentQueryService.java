package com.trident.placement.service;

import com.trident.placement.dto.tpo.StudentMgmtDtos.BatchInfo;
import com.trident.placement.dto.tpo.StudentMgmtDtos.BatchOption;
import com.trident.placement.dto.tpo.StudentMgmtDtos.BranchRow;
import com.trident.placement.dto.tpo.StudentMgmtDtos.PageResult;
import com.trident.placement.dto.tpo.StudentMgmtDtos.Row;
import com.trident.placement.dto.tpo.StudentMgmtDtos.Stats;
import com.trident.placement.dto.tpo.StudentMgmtDtos.StudentFilter;
import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.util.BatchYearResolver;
import com.trident.placement.util.CsvUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Batch-aware, server-side student queries for the TPO Student Management screen.
 *
 * Everything (batch scope, filters, sorting, pagination, statistics) is applied in Oracle,
 * so the browser only ever receives one page. One shared FROM / WHERE builder feeds the
 * list, the statistics, the branch analytics and the export, which guarantees that all
 * of them describe exactly the same set of students.
 *
 * No new tables or columns are used: STUDENT, student_cgpa, applications, eligible_drives, drives.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TpoStudentQueryService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_EXPORT_ROWS = 50000;

    private static final Set<String> SCOPES = Set.of("BATCH", "ALUMNI", "ALL", "UNASSIGNED");
    private static final Set<String> PLACEMENT_STATUSES = Set.of(
            "PLACED", "UNPLACED", "MULTIPLE_OFFERS", "IN_PROCESS", "AWAITING_RESULT", "NOT_SELECTED", "NOT_APPLIED",
            "APPLIED_NO_OFFER", "APPLIED_ONLY");
    private static final Set<String> ELIGIBILITIES = Set.of("ELIGIBLE", "NOT_ELIGIBLE", "UPCOMING");

    private static final String BRANCH_EXPR = "NVL(UPPER(TRIM(s.BRANCH_CODE)), 'UNKNOWN')";

    private static final String SELECT_COLUMNS = """
            SELECT s.REGDNO AS regdno, s.NAME AS sname, s.EMAIL AS email, s.PHNO AS phno,
                   NVL(UPPER(TRIM(s.BRANCH_CODE)), 'UNKNOWN') AS branch, s.COURSE AS course,
                   s.DEGREE_YOP AS yop, s.ADMISSIONYEAR AS adm,
                   c.cgpa AS cgpa, c.updated_at AS cgpa_updated,
                   NVL(a.total_apps, 0) AS total_apps, NVL(a.active_apps, 0) AS active_apps,
                   NVL(a.offers, 0) AS offers, NVL(e.elig, 0) AS elig
            """;

    private static final String FROM_CLAUSE = """
            FROM STUDENT s
            LEFT JOIN student_cgpa c ON c.regdno = s.REGDNO
            LEFT JOIN (
                SELECT regdno AS a_regdno,
                       COUNT(*) AS total_apps,
                       SUM(CASE WHEN status IN ('APPLIED', 'SHORTLISTED') THEN 1 ELSE 0 END) AS active_apps,
                       SUM(CASE WHEN status = 'SHORTLISTED' THEN 1 ELSE 0 END) AS shortlisted_apps,
                       SUM(CASE WHEN status = 'APPROVED' THEN 1 ELSE 0 END) AS offers
                FROM applications
                GROUP BY regdno
            ) a ON a.a_regdno = s.REGDNO
            LEFT JOIN (
                SELECT regdno AS e_regdno, COUNT(*) AS elig
                FROM eligible_drives
                GROUP BY regdno
            ) e ON e.e_regdno = s.REGDNO
            """;

    @PersistenceContext
    private EntityManager em;

    @Value("${tpo.students.allow-all-scope:true}")
    private boolean allowAllScope;

    private final StudentRepository studentRepository;

    // ══════════════════════════════════════════════════════════════════════════
    // Batches
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public BatchInfo getBatches() {
        List<Object[]> rows = rows("SELECT DEGREE_YOP, COUNT(*) FROM STUDENT WHERE DEGREE_YOP IS NOT NULL "
                + "GROUP BY DEGREE_YOP ORDER BY DEGREE_YOP DESC");

        List<Long> years = new ArrayList<>();
        for (Object[] r : rows) years.add(num(r[0]));
        Long active = BatchYearResolver.resolveActiveYear(years);

        List<BatchOption> options = new ArrayList<>();
        long alumni = 0;
        for (Object[] r : rows) {
            long year = num(r[0]);
            long count = num(r[1]);
            String category = active != null && year == active ? "ACTIVE"
                    : active != null && year > active ? "UPCOMING" : "PREVIOUS";
            if ("PREVIOUS".equals(category)) alumni += count;
            options.add(BatchOption.builder().year(year).studentCount(count).category(category).build());
        }

        long withoutYop = num(single("SELECT COUNT(*) FROM STUDENT WHERE DEGREE_YOP IS NULL"));

        List<String> admissionYears = new ArrayList<>();
        for (Object o : em.createNativeQuery("SELECT DISTINCT TRIM(ADMISSIONYEAR) FROM STUDENT "
                + "WHERE ADMISSIONYEAR IS NOT NULL ORDER BY 1 DESC").getResultList()) {
            if (o != null) admissionYears.add(String.valueOf(o));
        }

        return BatchInfo.builder()
                .activeYear(active)
                .batches(options)
                .admissionYears(admissionYears)
                .totalStudents(studentRepository.count())
                .alumniCount(alumni)
                .studentsWithoutPassoutYear(withoutYop)
                .allScopeEnabled(allowAllScope)
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // List
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public PageResult list(StudentFilter f) {
        Long activeYear = activeYear();
        int size = Math.min(Math.max(f.getSize(), 1), MAX_PAGE_SIZE);
        int page = Math.max(f.getPage(), 0);

        Where w = buildWhere(f, activeYear, true, true);
        long total = num(single("SELECT COUNT(*) " + FROM_CLAUSE + w.sql, w.params));

        List<Row> content = total == 0
                ? new ArrayList<>()
                : fetchRows(w, orderBy(f), page * size, page * size + size);

        return PageResult.builder()
                .content(content)
                .page(page)
                .size(size)
                .totalElements(total)
                .totalPages((int) Math.ceil(total / (double) size))
                .passoutYear(resolvedYear(f, activeYear))
                .scope(scopeOf(f))
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Statistics (ignore the status-type filters so the cards are a full breakdown)
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public Stats getStats(StudentFilter f) {
        Where w = buildWhere(f, activeYear(), false, true);

        String sql = "SELECT COUNT(*), "
                + "SUM(CASE WHEN NVL(a.offers, 0) > 0 THEN 1 ELSE 0 END), "
                + "SUM(CASE WHEN NVL(a.offers, 0) > 1 THEN 1 ELSE 0 END), "
                + "SUM(CASE WHEN NVL(a.offers, 0) = 0 AND NVL(a.active_apps, 0) > 0 THEN 1 ELSE 0 END), "
                + "SUM(CASE WHEN NVL(a.offers, 0) = 0 AND NVL(a.total_apps, 0) > 0 AND NVL(a.active_apps, 0) = 0 THEN 1 ELSE 0 END), "
                + "SUM(CASE WHEN NVL(a.total_apps, 0) = 0 THEN 1 ELSE 0 END), "
                + "SUM(CASE WHEN NVL(e.elig, 0) > 0 THEN 1 ELSE 0 END), "
                // pipeline: furthest stage reached (offer > shortlisted > applied)
                + "SUM(CASE WHEN NVL(a.offers, 0) = 0 AND NVL(a.shortlisted_apps, 0) > 0 THEN 1 ELSE 0 END), "
                + "SUM(CASE WHEN NVL(a.offers, 0) = 0 AND NVL(a.shortlisted_apps, 0) = 0 AND NVL(a.active_apps, 0) > 0 THEN 1 ELSE 0 END), "
                + "SUM(NVL(a.offers, 0)) "
                + FROM_CLAUSE + w.sql;

        Object[] r = firstRow(sql, w.params);
        long total = num(r[0]);
        long placed = num(r[1]);

        return Stats.builder()
                .awaitingResult(num(r[7]))
                .appliedOnly(num(r[8]))
                .totalOffers(num(r[9]))
                .total(total)
                .placed(placed)
                .multipleOffers(num(r[2]))
                .activeApplicants(num(r[3]))
                .notSelected(num(r[4]))
                .notApplied(num(r[5]))
                .unplaced(total - placed)
                .eligible(num(r[6]))
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Branch analytics (respects batch / search / CGPA, but NOT the branch filter itself)
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public List<BranchRow> getBranchAnalytics(StudentFilter f) {
        Where w = buildWhere(f, activeYear(), false, false);

        String sql = "SELECT " + BRANCH_EXPR + ", COUNT(*), "
                + "SUM(CASE WHEN NVL(e.elig, 0) > 0 THEN 1 ELSE 0 END), "
                + "SUM(CASE WHEN NVL(a.offers, 0) > 0 THEN 1 ELSE 0 END) "
                + FROM_CLAUSE + w.sql
                + " GROUP BY " + BRANCH_EXPR + " ORDER BY " + BRANCH_EXPR;

        List<BranchRow> out = new ArrayList<>();
        for (Object[] r : rows(sql, w.params)) {
            long total = num(r[1]);
            long placed = num(r[3]);
            out.add(BranchRow.builder()
                    .branch(String.valueOf(r[0]))
                    .total(total)
                    .eligible(num(r[2]))
                    .placed(placed)
                    .unplaced(total - placed)
                    .placementPercent(total == 0 ? 0.0 : Math.round(placed * 10000.0 / total) / 100.0)
                    .build());
        }
        out.sort((x, y) -> Double.compare(y.getPlacementPercent(), x.getPlacementPercent()));
        return out;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Export (same filters as the list, no paging, capped)
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public String exportCsv(StudentFilter f) {
        Where w = buildWhere(f, activeYear(), true, true);
        List<Row> rows = fetchRows(w, orderBy(f), 0, MAX_EXPORT_ROWS);

        StringBuilder sb = new StringBuilder();
        sb.append(CsvUtil.row("Reg No", "Name", "Email", "Phone", "Branch", "Course", "Passout Year",
                "Admission Year", "CGPA", "CGPA Updated", "Applications", "Active Applications",
                "Offers", "Placement Status")).append("\r\n");
        for (Row r : rows) {
            sb.append(CsvUtil.row(r.getRegdno(), r.getName(), r.getEmail(), r.getPhone(), r.getBranch(),
                    r.getCourse(), r.getPassoutYear(), r.getAdmissionYear(), r.getCgpa(), r.getCgpaUpdatedAt(),
                    r.getTotalApplications(), r.getActiveApplications(), r.getOffers(),
                    r.getPlacementStatus())).append("\r\n");
        }
        return sb.toString();
    }

    /** Placement status from the three counts (shared with the profile service). */
    public static String statusOf(long totalApps, long activeApps, long offers) {
        if (offers > 0) return "PLACED";
        if (activeApps > 0) return "IN_PROCESS";
        if (totalApps > 0) return "NOT_SELECTED";
        return "NOT_APPLIED";
    }

    // ══════════════════════════════════════════════════════════════════════════
    // WHERE builder
    // ══════════════════════════════════════════════════════════════════════════

    private static class Where {
        final StringBuilder sql = new StringBuilder(" WHERE 1 = 1");
        final Map<String, Object> params = new LinkedHashMap<>();
    }

    private Where buildWhere(StudentFilter f, Long activeYear, boolean withStatusFilters, boolean withBranch) {
        Where w = new Where();

        // ── Batch scope ──
        String scope = scopeOf(f);
        switch (scope) {
            case "BATCH": {
                Long yop = resolvedYear(f, activeYear);
                if (yop != null) {
                    w.sql.append(" AND s.DEGREE_YOP = :yop");
                    w.params.put("yop", yop);
                }
                break;
            }
            case "ALUMNI":
                if (activeYear != null) {
                    w.sql.append(" AND s.DEGREE_YOP < :activeYear");
                    w.params.put("activeYear", activeYear);
                } else {
                    w.sql.append(" AND 1 = 0");
                }
                break;
            case "UNASSIGNED":
                w.sql.append(" AND s.DEGREE_YOP IS NULL");
                break;
            case "ALL":
                if (!allowAllScope) {
                    throw new IllegalArgumentException("Viewing all students at once is disabled");
                }
                break;
            default:
                throw new IllegalArgumentException("Unknown scope: " + scope);
        }

        if (notBlank(f.getAdmissionYear())) {
            w.sql.append(" AND TRIM(s.ADMISSIONYEAR) = :adm");
            w.params.put("adm", f.getAdmissionYear().trim());
        }

        if (withBranch && notBlank(f.getBranch()) && !"ALL".equalsIgnoreCase(f.getBranch().trim())) {
            w.sql.append(" AND ").append(BRANCH_EXPR).append(" = :branch");
            w.params.put("branch", f.getBranch().trim().toUpperCase(Locale.ROOT));
        }

        if (f.getMinCgpa() != null) {
            w.sql.append(" AND c.cgpa >= :minCgpa");
            w.params.put("minCgpa", f.getMinCgpa());
        }
        if (f.getMaxCgpa() != null) {
            w.sql.append(" AND c.cgpa <= :maxCgpa");
            w.params.put("maxCgpa", f.getMaxCgpa());
        }
        if (Boolean.TRUE.equals(f.getCgpaMissing())) {
            w.sql.append(" AND c.cgpa IS NULL");
        }

        if (notBlank(f.getQ())) {
            String escaped = f.getQ().trim().toLowerCase(Locale.ROOT)
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            w.sql.append(" AND (LOWER(s.NAME) LIKE :q ESCAPE '\\' OR LOWER(s.REGDNO) LIKE :q ESCAPE '\\'"
                    + " OR LOWER(s.EMAIL) LIKE :q ESCAPE '\\')");
            w.params.put("q", "%" + escaped + "%");
        }

        if (withStatusFilters) {
            appendPlacementStatus(w, f.getPlacementStatus());
            appendEligibility(w, f.getEligibility());
            appendApplicationStatus(w, f.getApplicationStatus());
        }
        return w;
    }

    private void appendPlacementStatus(Where w, String raw) {
        if (!notBlank(raw) || "ALL".equalsIgnoreCase(raw.trim())) return;
        String v = raw.trim().toUpperCase(Locale.ROOT);
        if (!PLACEMENT_STATUSES.contains(v)) throw new IllegalArgumentException("Unknown placement status: " + v);

        switch (v) {
            case "PLACED":
                w.sql.append(" AND NVL(a.offers, 0) > 0");
                break;
            case "MULTIPLE_OFFERS":
                w.sql.append(" AND NVL(a.offers, 0) > 1");
                break;
            case "UNPLACED":
                w.sql.append(" AND NVL(a.offers, 0) = 0");
                break;
            case "APPLIED_NO_OFFER":
                w.sql.append(" AND NVL(a.offers, 0) = 0 AND NVL(a.total_apps, 0) > 0");
                break;
            case "IN_PROCESS":
                w.sql.append(" AND NVL(a.offers, 0) = 0 AND NVL(a.active_apps, 0) > 0");
                break;
            case "AWAITING_RESULT":
                w.sql.append(" AND NVL(a.offers, 0) = 0 AND NVL(a.shortlisted_apps, 0) > 0");
                break;
            case "APPLIED_ONLY":
                w.sql.append(" AND NVL(a.offers, 0) = 0 AND NVL(a.shortlisted_apps, 0) = 0 AND NVL(a.active_apps, 0) > 0");
                break;
            case "NOT_SELECTED":
                w.sql.append(" AND NVL(a.offers, 0) = 0 AND NVL(a.total_apps, 0) > 0 AND NVL(a.active_apps, 0) = 0");
                break;
            default: // NOT_APPLIED
                w.sql.append(" AND NVL(a.total_apps, 0) = 0");
        }
    }

    private void appendEligibility(Where w, String raw) {
        if (!notBlank(raw) || "ALL".equalsIgnoreCase(raw.trim())) return;
        String v = raw.trim().toUpperCase(Locale.ROOT);
        if (!ELIGIBILITIES.contains(v)) throw new IllegalArgumentException("Unknown eligibility filter: " + v);

        switch (v) {
            case "ELIGIBLE":
                w.sql.append(" AND NVL(e.elig, 0) > 0");
                break;
            case "NOT_ELIGIBLE":
                w.sql.append(" AND NVL(e.elig, 0) = 0");
                break;
            default: // UPCOMING: unplaced, assigned to an open drive they have not applied to yet
                w.sql.append(" AND NVL(a.offers, 0) = 0 AND EXISTS ("
                        + "SELECT 1 FROM eligible_drives ed JOIN drives d ON d.ID = ed.DRIVE_ID "
                        + "WHERE ed.regdno = s.REGDNO AND d.STATUS = 'OPEN' AND d.LAST_DATE >= TRUNC(SYSDATE) "
                        + "AND NOT EXISTS (SELECT 1 FROM applications ap WHERE ap.regdno = s.REGDNO AND ap.drive_id = d.ID))");
        }
    }

    private void appendApplicationStatus(Where w, String raw) {
        if (!notBlank(raw) || "ALL".equalsIgnoreCase(raw.trim())) return;
        ApplicationStatus st;
        try {
            st = ApplicationStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Unknown application status: " + raw);
        }
        w.sql.append(" AND EXISTS (SELECT 1 FROM applications x WHERE x.regdno = s.REGDNO AND x.status = :appStatus)");
        w.params.put("appStatus", st.name());
    }

    private String orderBy(StudentFilter f) {
        String key = f.getSort() == null ? "name" : f.getSort().trim();
        String dir = "desc".equalsIgnoreCase(f.getDir()) ? "DESC" : "ASC";

        String expr;
        switch (key) {
            case "regdno":
                expr = "s.REGDNO";
                break;
            case "branch":
                expr = BRANCH_EXPR;
                break;
            case "passoutYear":
                expr = "s.DEGREE_YOP";
                break;
            case "cgpa":
                expr = "c.cgpa";
                break;
            case "applications":
                expr = "NVL(a.total_apps, 0)";
                break;
            case "offers":
                expr = "NVL(a.offers, 0)";
                break;
            default:
                expr = "UPPER(s.NAME)";
        }
        return " ORDER BY " + expr + " " + dir + " NULLS LAST, s.REGDNO ASC";
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Execution helpers
    // ══════════════════════════════════════════════════════════════════════════

    private List<Row> fetchRows(Where w, String orderBy, int startRow, int endRow) {
        String sql = "SELECT * FROM (SELECT q.*, ROWNUM rn FROM ("
                + SELECT_COLUMNS + FROM_CLAUSE + w.sql + orderBy
                + ") q WHERE ROWNUM <= :endRow) WHERE rn > :startRow";

        Map<String, Object> params = new LinkedHashMap<>(w.params);
        params.put("endRow", endRow);
        params.put("startRow", startRow);

        List<Row> out = new ArrayList<>();
        for (Object[] r : rows(sql, params)) {
            long total = num(r[10]);
            long active = num(r[11]);
            long offers = num(r[12]);
            out.add(Row.builder()
                    .regdno(str(r[0]))
                    .name(str(r[1]))
                    .email(str(r[2]))
                    .phone(str(r[3]))
                    .branch(str(r[4]))
                    .course(str(r[5]))
                    .passoutYear(r[6] == null ? null : num(r[6]))
                    .admissionYear(str(r[7]))
                    .cgpa(dbl(r[8]))
                    .cgpaUpdatedAt(iso(r[9]))
                    .totalApplications(total)
                    .activeApplications(active)
                    .offers(offers)
                    .eligibleDrives(num(r[13]))
                    .placementStatus(statusOf(total, active, offers))
                    .build());
        }
        return out;
    }

    private Long activeYear() {
        return BatchYearResolver.resolveActiveYear(studentRepository.findDistinctDegreeYops());
    }

    private static String scopeOf(StudentFilter f) {
        String s = f.getScope() == null || f.getScope().isBlank() ? "BATCH" : f.getScope().trim().toUpperCase(Locale.ROOT);
        if (!SCOPES.contains(s)) throw new IllegalArgumentException("Unknown scope: " + s);
        return s;
    }

    private static Long resolvedYear(StudentFilter f, Long activeYear) {
        if (!"BATCH".equals(scopeOf(f))) return null;
        return f.getPassoutYear() != null ? f.getPassoutYear() : activeYear;
    }

    private List<Object[]> rows(String sql) {
        return rows(sql, new LinkedHashMap<>());
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> rows(String sql, Map<String, Object> params) {
        Query q = em.createNativeQuery(sql);
        for (Map.Entry<String, Object> e : params.entrySet()) q.setParameter(e.getKey(), e.getValue());
        List<Object> raw = q.getResultList();
        List<Object[]> out = new ArrayList<>();
        for (Object o : raw) {
            out.add(o instanceof Object[] ? (Object[]) o : new Object[]{o});
        }
        return out;
    }

    private Object[] firstRow(String sql, Map<String, Object> params) {
        List<Object[]> r = rows(sql, params);
        return r.isEmpty() ? new Object[16] : r.get(0);
    }

    private Object single(String sql) {
        return single(sql, new LinkedHashMap<>());
    }

    private Object single(String sql, Map<String, Object> params) {
        Query q = em.createNativeQuery(sql);
        for (Map.Entry<String, Object> e : params.entrySet()) q.setParameter(e.getKey(), e.getValue());
        return q.getSingleResult();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static long num(Object o) {
        return o == null ? 0L : ((Number) o).longValue();
    }

    private static Double dbl(Object o) {
        return o == null ? null : ((Number) o).doubleValue();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String iso(Object o) {
        if (o == null) return null;
        if (o instanceof Timestamp) return ((Timestamp) o).toLocalDateTime().toString();
        if (o instanceof LocalDateTime) return o.toString();
        return o.toString();
    }
}
