package com.trident.placement.service.eligibility;

import com.trident.placement.entity.Drive;
import com.trident.placement.entity.DriveEligibility;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentCareer;
import com.trident.placement.enums.Institution;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * THE drive eligibility rule. Every place that decides whether a student fits a drive (preview,
 * publish, recompute, student drive list, apply, TPO bulk assign) uses this class.
 *
 * A student qualifies when BOTH hold:
 *  1. any one of the drive's DRIVE_ELIGIBILITY rows matches the student's institution, course,
 *     branch and pass-out year; and
 *  2. the student meets every 10th / 12th / diploma / graduation minimum set on the drive.
 * CGPA is checked separately by the callers that already did so.
 *
 * Backlogs: DRIVE_JD.BACKLOGS_ALLOWED is information shown to students. The portal has no current
 * backlog count per student, so nothing here can enforce it.
 *
 * Old rows (INSTITUTION is null) were saved before institutions were recorded. They keep the
 * meaning they always had: branch + course + year at any institution, or branch only when the
 * course or year was not recorded.
 */
public final class EligibilityRules {

    /** College code of TAT inside a 10-digit registration number (characters 5-7), as in the ERP's GETCOLLEGENAME. */
    private static final String TAT_COLLEGE_CODE = "289";

    private EligibilityRules() {
    }

    /**
     * The student's institution, from the first source that is certain:
     * STUDENT.COLLEGENAME, then TAT's college code in the registration number, then a course that
     * only one institution offers. Empty when none decides it (e.g. an MBA student with no college
     * recorded): such a student is not guessed into either institution.
     */
    public static Optional<Institution> institutionOf(Student s) {
        Optional<Institution> recorded = Institution.parse(s.getCollegeName());
        if (recorded.isPresent()) return recorded;
        String regdno = s.getRegdno() == null ? "" : s.getRegdno().trim();
        if (regdno.length() == 10 && TAT_COLLEGE_CODE.equals(regdno.substring(4, 7))) return Optional.of(Institution.TAT);
        Set<Institution> offeredBy = ProgramCatalog.offeredBy(s.getCourse());
        return offeredBy.size() == 1 ? Optional.of(offeredBy.iterator().next()) : Optional.empty();
    }

    /** The first row that matches the student's institution, course, branch and year. */
    public static Optional<DriveEligibility> matchingRow(Student s, List<DriveEligibility> rows, Drive drive) {
        if (rows == null) return Optional.empty();
        return rows.stream().filter(r -> matches(s, r, drive)).findFirst();
    }

    public static boolean matches(Student s, DriveEligibility row, Drive drive) {
        String course = course(row, drive);
        Long year = year(row, drive);
        if (row.getInstitution() == null) {
            if (row.getBranchCode() == null || !sameText(row.getBranchCode(), s.getBranchCode())) return false;
            if (course == null || year == null) return true;
            return ProgramCatalog.key(course).equals(ProgramCatalog.key(s.getCourse())) && year.equals(s.getDegreeYop());
        }
        if (year == null || !year.equals(s.getDegreeYop())) return false;
        if (institutionOf(s).orElse(null) != row.getInstitution()) return false;
        ProgramCatalog.Level level = ProgramCatalog.find(row.getInstitution(), course).orElse(null);
        if (level == null || !level.keys().contains(ProgramCatalog.key(s.getCourse()))) return false;
        String branch = ProgramCatalog.key(s.getBranchCode());
        return level.branches().stream()
                .filter(b -> b.code().equals(row.getBranchCode()))
                .anyMatch(b -> b.keys().contains(branch));
    }

    /**
     * True when the row pins the batch. Old rows without a course or year do not, so callers keep
     * their "final year" safeguard for those.
     */
    public static boolean checksYear(DriveEligibility row, Drive drive) {
        return year(row, drive) != null && (row.getInstitution() != null || course(row, drive) != null);
    }

    /** A missing or zero mark does not meet a minimum. */
    public static boolean meetsMarks(StudentCareer c, Drive d) {
        return meets(c == null ? null : c.getTenthPercentage(), d.getMinTenthPercent())
                && meets(c == null ? null : c.getTwelvthPercentage(), d.getMinTwelfthPercent())
                && meets(c == null ? null : c.getDiplomaPercentage(), d.getMinDiplomaPercent())
                && meets(c == null ? null : c.getGraduationPercentage(), d.getMinGraduationPercent());
    }

    private static boolean meets(BigDecimal mark, BigDecimal min) {
        return min == null || (mark != null && mark.signum() > 0 && mark.compareTo(min) >= 0);
    }

    static String course(DriveEligibility row, Drive drive) {
        return row.getCourse() != null ? row.getCourse() : drive.getEligibleCourse();
    }

    static Long year(DriveEligibility row, Drive drive) {
        return row.getPassoutYear() != null ? row.getPassoutYear() : drive.getPassoutYear();
    }

    private static boolean sameText(String a, String b) {
        return b != null && a.trim().equalsIgnoreCase(b.trim());
    }
}
