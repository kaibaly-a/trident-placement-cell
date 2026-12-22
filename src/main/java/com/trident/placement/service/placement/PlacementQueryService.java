package com.trident.placement.service.placement;

import com.trident.placement.dto.tpo.PlacementDtos.PlacementFilter;
import com.trident.placement.dto.tpo.PlacementDtos.PlacementPage;
import com.trident.placement.dto.tpo.PlacementDtos.PlacementRow;
import com.trident.placement.dto.tpo.PlacementDtos.PlacementSummary;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.util.BatchYearResolver;
import com.trident.placement.util.CsvUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Placed Students list. Filtering, sorting and paging run in Oracle (11g syntax).
 * A row is an APPROVED application - the same rule that makes a student "placed" everywhere else.
 */
@Service
@RequiredArgsConstructor
public class PlacementQueryService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_EXPORT_ROWS = 50000;

    private static final String BRANCH = "NVL(UPPER(TRIM(s.BRANCH_CODE)), 'UNKNOWN')";
    private static final String CTC = "NVL(o.ANNUAL_CTC, d.LPA_PACKAGE)";
    private static final String OFFER_COUNT =
            "(SELECT COUNT(*) FROM applications x WHERE x.regdno = ap.regdno AND x.status = 'APPROVED')";
    private static final String CONFIRMED = "o.OFFER_STATUS = 'ACCEPTED' AND o.VERIFIED_AT IS NOT NULL";
    private static final String UNVERIFIED = "o.OFFER_STATUS = 'ACCEPTED' AND o.VERIFIED_AT IS NULL";
    /** Closed offers and finished joinings need no follow-up. */
    private static final String FOLLOW_UP_DUE = "o.FOLLOW_UP_DATE <= :today AND o.JOINING_STATUS IN ('PENDING', 'DELAYED')"
            + " AND o.OFFER_STATUS IN ('RECEIVED', 'PENDING_RESPONSE', 'ACCEPTED')";
    private static final String JOINING_OVERDUE = "o.OFFER_STATUS = 'ACCEPTED' AND o.EXPECTED_JOINING_DATE < :today"
            + " AND o.JOINING_STATUS IN ('PENDING', 'DELAYED')";

    static final String FROM = """
             FROM applications ap
             JOIN STUDENT s ON s.REGDNO = ap.regdno
             JOIN DRIVES d ON d.ID = ap.drive_id
             LEFT JOIN PLACEMENT_OFFER o ON o.APPLICATION_ID = ap.id
             WHERE ap.status = 'APPROVED'
            """;

    private static final String COLUMNS = "SELECT ap.id AS app_id, s.REGDNO AS regdno, s.NAME AS sname, s.EMAIL AS email,"
            + " s.DEGREE_YOP AS yop, " + BRANCH + " AS branch, d.COMPANY_NAME AS company, d.JOB_ROLE AS job_role,"
            + " " + CTC + " AS ctc, CASE WHEN o.ANNUAL_CTC IS NULL THEN 1 ELSE 0 END AS ctc_from_drive,"
            + " o.OFFER_STATUS AS offer_status, CASE WHEN o.VERIFIED_AT IS NULL THEN 0 ELSE 1 END AS verified,"
            + " " + OFFER_COUNT + " AS offer_count, o.EXPECTED_JOINING_DATE AS expected_date,"
            + " CASE WHEN o.OFFER_STATUS = 'ACCEPTED' THEN o.JOINING_STATUS END AS joining_status,"
            + " o.FOLLOW_UP_DATE AS follow_up_date,"
            + " CASE WHEN " + FOLLOW_UP_DUE + " THEN 1 ELSE 0 END AS follow_up_due,"
            + " CASE WHEN " + JOINING_OVERDUE + " THEN 1 ELSE 0 END AS joining_overdue";

    private static final Map<String, String> SORTS = Map.ofEntries(
            Map.entry("name", "UPPER(s.NAME)"), Map.entry("batch", "s.DEGREE_YOP"), Map.entry("branch", BRANCH),
            Map.entry("company", "UPPER(d.COMPANY_NAME)"), Map.entry("role", "UPPER(d.JOB_ROLE)"), Map.entry("package", CTC),
            Map.entry("offerStatus", "o.OFFER_STATUS"), Map.entry("expectedJoining", "o.EXPECTED_JOINING_DATE"),
            Map.entry("joiningStatus", "CASE WHEN o.OFFER_STATUS = 'ACCEPTED' THEN o.JOINING_STATUS END"));

    private static final Set<String> OFFER_STATUSES = Set.of("RECEIVED", "PENDING_RESPONSE", "ACCEPTED", "DECLINED", "WITHDRAWN");
    private static final Set<String> JOINING_STATUSES = Set.of("PENDING", "JOINED", "DELAYED", "DID_NOT_JOIN");

    @PersistenceContext
    private EntityManager em;

    /** Same switch as Student Management. */
    @Value("${tpo.students.allow-all-scope:true}")
    private boolean allowAllScope = true;

    private final StudentRepository students;

    @Transactional(readOnly = true)
    public PlacementPage list(PlacementFilter f) {
        Long active = BatchYearResolver.resolveActiveYear(students.findDistinctDegreeYops());
        int size = Math.min(Math.max(f.getSize(), 1), MAX_PAGE_SIZE);
        int page = Math.min(Math.max(f.getPage(), 0), Integer.MAX_VALUE / MAX_PAGE_SIZE - 1);
        Sql where = where(f, active, true);

        long total = num(rows("SELECT COUNT(*)" + FROM + where.text, where.params).get(0)[0]);
        return PlacementPage.builder()
                .content(total == 0 ? List.of() : fetch(where, f, page * size, page * size + size))
                .page(page).size(size).totalElements(total).totalPages((int) Math.ceil(total / (double) size))
                .passoutYear("BATCH".equals(scope(f)) ? year(f, active) : null)
                .summary(summary(f, active))
                .build();
    }

    @Transactional(readOnly = true)
    public String exportCsv(PlacementFilter f) {
        Long active = BatchYearResolver.resolveActiveYear(students.findDistinctDegreeYops());
        StringBuilder sb = new StringBuilder(CsvUtil.row("Reg No", "Name", "Email", "Batch", "Department", "Company", "Role",
                "Package (LPA)", "Offer status", "Verified", "Final offer", "Expected joining", "Joining status", "Follow-up date"));
        for (PlacementRow r : fetch(where(f, active, true), f, 0, MAX_EXPORT_ROWS)) {
            sb.append("\r\n").append(CsvUtil.row(r.getRegdno(), r.getName(), r.getEmail(), r.getPassoutYear(), r.getBranch(),
                    r.getCompany(), r.getRole(), r.getAnnualCtc(), r.getOfferStatus() == null ? "NOT_RECORDED" : r.getOfferStatus(),
                    r.isVerified() ? "Yes" : "No", r.isFinalOffer() ? "Yes" : "No", r.getExpectedJoiningDate(),
                    r.getJoiningStatus(), r.getFollowUpDate()));
        }
        return sb.toString();
    }

    private PlacementSummary summary(PlacementFilter f, Long active) {
        Sql w = where(f, active, false);
        Object[] r = rows(summarySql(w.text), withToday(w.params)).get(0);
        List<String> branches = new ArrayList<>();
        for (Object[] b : rows("SELECT DISTINCT " + BRANCH + " AS branch" + FROM + w.text + " ORDER BY 1", w.params)) {
            branches.add(String.valueOf(b[0]));
        }
        return PlacementSummary.builder()
                .placedStudents(num(r[0])).selections(num(r[1])).notRecorded(num(r[2])).confirmed(num(r[3]))
                .unverified(num(r[4])).joined(num(r[5])).followUpDue(num(r[6])).joiningOverdue(num(r[7]))
                .branches(branches).build();
    }

    static String summarySql(String where) {
        return "SELECT COUNT(DISTINCT ap.regdno), COUNT(*), " + count("o.OFFER_ID IS NULL") + ", " + count(CONFIRMED) + ", "
                + count(UNVERIFIED) + ", " + count("o.JOINING_STATUS = 'JOINED'") + ", " + count(FOLLOW_UP_DUE) + ", "
                + count(JOINING_OVERDUE) + FROM + where;
    }

    private static String count(String condition) {
        return "SUM(CASE WHEN " + condition + " THEN 1 ELSE 0 END)";
    }

    // ── SQL building ─────────────────────────────────────────────────────────

    record Sql(String text, Map<String, Object> params) {
    }

    Sql where(PlacementFilter f, Long active, boolean allFilters) {
        StringBuilder w = new StringBuilder();
        Map<String, Object> p = new LinkedHashMap<>();
        switch (scope(f)) {
            case "BATCH" -> {
                Long y = year(f, active);
                if (y != null) {
                    w.append(" AND s.DEGREE_YOP = :yop");
                    p.put("yop", y);
                }
            }
            case "ALUMNI" -> {
                if (active == null) w.append(" AND 1 = 0");
                else {
                    w.append(" AND s.DEGREE_YOP < :activeYear");
                    p.put("activeYear", active);
                }
            }
            case "UNASSIGNED" -> w.append(" AND s.DEGREE_YOP IS NULL");
            case "ALL" -> {
                if (!allowAllScope) throw ApiException.badRequest("Viewing all batches at once is disabled.");
            }
            default -> throw ApiException.badRequest("Unknown batch selection.");
        }
        if (!allFilters) return new Sql(w.toString(), p);

        String branch = key(f.getBranch());
        if (branch != null) {
            w.append(" AND ").append(BRANCH).append(" = :branch");
            p.put("branch", branch);
        }
        String offer = key(f.getOfferStatus());
        if ("NOT_RECORDED".equals(offer)) w.append(" AND o.OFFER_ID IS NULL");
        else if (offer != null) {
            if (!OFFER_STATUSES.contains(offer)) throw ApiException.badRequest("Unknown offer status.");
            w.append(" AND o.OFFER_STATUS = :offerStatus");
            p.put("offerStatus", offer);
        }
        String joining = key(f.getJoiningStatus());
        if (joining != null) {
            if (!JOINING_STATUSES.contains(joining)) throw ApiException.badRequest("Unknown joining status.");
            w.append(" AND o.OFFER_STATUS = 'ACCEPTED' AND o.JOINING_STATUS = :joiningStatus");
            p.put("joiningStatus", joining);
        }
        String view = key(f.getView());
        if (view != null) {
            w.append(" AND ").append(switch (view) {
                case "CONFIRMED" -> CONFIRMED;
                case "UNVERIFIED" -> UNVERIFIED;
                case "FOLLOW_UP_DUE" -> FOLLOW_UP_DUE;
                case "JOINING_OVERDUE" -> JOINING_OVERDUE;
                case "MULTIPLE_OFFERS" -> OFFER_COUNT + " > 1";
                default -> throw ApiException.badRequest("Unknown view.");
            });
            if (view.equals("FOLLOW_UP_DUE") || view.equals("JOINING_OVERDUE")) p.put("today", Date.valueOf(LocalDate.now()));
        }
        if (f.getQ() != null && !f.getQ().isBlank()) {
            w.append(" AND (LOWER(s.NAME) LIKE :q ESCAPE '\\' OR LOWER(s.REGDNO) LIKE :q ESCAPE '\\'"
                    + " OR LOWER(d.COMPANY_NAME) LIKE :q ESCAPE '\\' OR LOWER(d.JOB_ROLE) LIKE :q ESCAPE '\\')");
            p.put("q", "%" + f.getQ().trim().toLowerCase(Locale.ROOT)
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        return new Sql(w.toString(), p);
    }

    /** ROWNUM paging: this Oracle version has no FETCH FIRST. */
    static String pageSql(String where, PlacementFilter f) {
        String sort = SORTS.getOrDefault(f.getSort() == null ? "" : f.getSort(), SORTS.get("name"));
        String dir = "desc".equalsIgnoreCase(f.getDir()) ? "DESC" : "ASC";
        return "SELECT * FROM (SELECT q.*, ROWNUM AS rn FROM (" + COLUMNS + FROM + where
                + " ORDER BY " + sort + " " + dir + " NULLS LAST, s.REGDNO, ap.id) q WHERE ROWNUM <= :endRow) WHERE rn > :startRow";
    }

    private List<PlacementRow> fetch(Sql where, PlacementFilter f, int startRow, int endRow) {
        Map<String, Object> p = withToday(where.params);
        p.put("startRow", startRow);
        p.put("endRow", endRow);
        List<PlacementRow> out = new ArrayList<>();
        for (Object[] r : rows(pageSql(where.text, f), p)) {
            String offerStatus = str(r[10]);
            out.add(PlacementRow.builder()
                    .applicationId(num(r[0])).regdno(str(r[1])).name(str(r[2])).email(str(r[3]))
                    .passoutYear(r[4] == null ? null : num(r[4])).branch(str(r[5])).company(str(r[6])).role(str(r[7]))
                    .annualCtc(r[8] == null ? null : ((Number) r[8]).doubleValue()).ctcFromDrive(num(r[9]) == 1)
                    .offerStatus(offerStatus).verified(num(r[11]) == 1).finalOffer("ACCEPTED".equals(offerStatus))
                    .offerCount(num(r[12])).expectedJoiningDate(date(r[13])).joiningStatus(str(r[14]))
                    .followUpDate(date(r[15])).followUpDue(num(r[16]) == 1).joiningOverdue(num(r[17]) == 1)
                    .build());
        }
        return out;
    }

    private static Map<String, Object> withToday(Map<String, Object> params) {
        Map<String, Object> p = new LinkedHashMap<>(params);
        p.put("today", Date.valueOf(LocalDate.now()));
        return p;
    }

    private static String scope(PlacementFilter f) {
        String s = key(f.getScope());
        return s == null ? (f.getScope() != null && "ALL".equalsIgnoreCase(f.getScope().trim()) ? "ALL" : "BATCH") : s;
    }

    private static Long year(PlacementFilter f, Long active) {
        return f.getPassoutYear() != null ? f.getPassoutYear() : active;
    }

    /** Upper-case filter value; blank and "ALL" mean no filter. */
    private static String key(String v) {
        if (v == null || v.isBlank() || "ALL".equalsIgnoreCase(v.trim())) return null;
        return v.trim().toUpperCase(Locale.ROOT);
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> rows(String sql, Map<String, Object> params) {
        Query q = em.createNativeQuery(sql);
        params.forEach(q::setParameter);
        List<Object[]> out = new ArrayList<>();
        for (Object o : (List<Object>) q.getResultList()) out.add(o instanceof Object[] a ? a : new Object[]{o});
        return out;
    }

    private static long num(Object o) {
        return o == null ? 0L : ((Number) o).longValue();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /** Oracle DATE columns can arrive as Date, Timestamp or LocalDateTime: keep yyyy-MM-dd. */
    private static String date(Object o) {
        if (o == null) return null;
        String s = o instanceof java.sql.Timestamp t ? t.toLocalDateTime().toString() : o.toString();
        return s.length() > 10 ? s.substring(0, 10) : s;
    }
}
