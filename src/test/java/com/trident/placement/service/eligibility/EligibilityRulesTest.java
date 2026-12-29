package com.trident.placement.service.eligibility;

import com.trident.placement.dto.admin.EligibilityDtos.ProgramGroup;
import com.trident.placement.dto.admin.EligibilityDtos.ProgramSelection;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.DriveEligibility;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentCareer;
import com.trident.placement.enums.Institution;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static com.trident.placement.enums.Institution.TACT;
import static com.trident.placement.enums.Institution.TAT;
import static org.junit.jupiter.api.Assertions.*;

class EligibilityRulesTest {

    private static final String TAT_REGDNO = "0000289000", OTHER_REGDNO = "0000999000";
    private final Drive drive = Drive.builder().passoutYear(2027L).build();

    private static Student student(String regdno, String college, String course, String branch, long year) {
        return Student.builder().regdno(regdno).collegeName(college).course(course).branchCode(branch).degreeYop(year).build();
    }

    private static DriveEligibility row(Institution i, String course, String branch, Long year) {
        return DriveEligibility.builder().institution(i).course(course).branchCode(branch).passoutYear(year).build();
    }

    private static List<ProgramCatalog.Choice> expand(ProgramSelection... s) {
        return ProgramCatalog.expand(List.of(s));
    }

    @Test
    void wholeLevelIncludesEveryBranchAndDuplicatesCollapse() {
        var all = expand(new ProgramSelection("TAT", "B.Tech", null), new ProgramSelection("tat", "B.TECH.", "Mechanical".substring(0, 4)));
        assertEquals(List.of("CSE", "CSAIML", "CSDS", "CST", "CSIT", "EEE", "EEVD", "ETC", "MECH", "VLSI", "BIOTECH", "CIVIL"),
                all.stream().map(ProgramCatalog.Choice::branch).toList());
    }

    @Test
    void rejectsProgramsTheInstitutionDoesNotOffer() {
        assertThrows(IllegalArgumentException.class, () -> expand(new ProgramSelection("TACT", "B.Tech", null)));
        assertThrows(IllegalArgumentException.class, () -> expand(new ProgramSelection("TAT", "B.Tech", "MBA")));
        assertThrows(IllegalArgumentException.class, () -> expand(new ProgramSelection("XYZ", "MBA", null)));
        assertThrows(IllegalArgumentException.class, () -> expand());
    }

    @Test
    void mbaAndMcaStaySeparatePerInstitution() {
        for (String p : List.of("MBA", "MCA")) {
            Student tat = student(OTHER_REGDNO, "TAT", p, p, 2027), tact = student(OTHER_REGDNO, "TACT", p, p, 2027);
            Student unknown = student(OTHER_REGDNO, null, p, p, 2027);
            assertTrue(EligibilityRules.matches(tat, row(TAT, p, p, 2027L), drive));
            assertFalse(EligibilityRules.matches(tact, row(TAT, p, p, 2027L), drive));
            assertTrue(EligibilityRules.matches(tact, row(TACT, p, p, 2027L), drive));
            assertFalse(EligibilityRules.matches(unknown, row(TAT, p, p, 2027L), drive));
            assertFalse(EligibilityRules.matches(unknown, row(TACT, p, p, 2027L), drive));
        }
    }

    @Test
    void institutionComesOnlyFromCertainSources() {
        assertEquals(Optional.of(TACT), EligibilityRules.institutionOf(student(TAT_REGDNO, "tact ", "MBA", "MBA", 2027)));
        assertEquals(Optional.of(TAT), EligibilityRules.institutionOf(student(TAT_REGDNO, null, "MBA", "MBA", 2027)));
        assertEquals(Optional.of(TAT), EligibilityRules.institutionOf(student(OTHER_REGDNO, null, "B.TECH.", "CSE", 2027)));
        assertEquals(Optional.of(TACT), EligibilityRules.institutionOf(student(null, null, "BCA", "BCA", 2027)));
        assertEquals(Optional.empty(), EligibilityRules.institutionOf(student(OTHER_REGDNO, null, "MCA", "MCA", 2027)));
    }

    @Test
    void cstAndCsitStudentsMatchTheWholeBtechLevel() {
        List<DriveEligibility> rows = expand(new ProgramSelection("TAT", "B.Tech", null)).stream()
                .map(c -> row(c.institution(), c.course(), c.branch(), 2027L)).toList();
        for (String b : List.of("CST", "CSIT")) {
            assertTrue(EligibilityRules.matchingRow(student(TAT_REGDNO, null, "B.TECH.", b, 2027), rows, drive).isPresent());
        }
    }

    @Test
    void matchesAnyOptionButCourseBranchAndYearMustAllAgree() {
        List<DriveEligibility> rows = List.of(row(TAT, "B.Tech", "CSAIML", 2027L), row(TACT, "M.Sc", "MSCBT", 2027L));
        assertTrue(EligibilityRules.matchingRow(student(TAT_REGDNO, null, "B.TECH.", "csaiml ", 2027), rows, drive).isPresent());
        assertTrue(EligibilityRules.matchingRow(student(null, "TACT", "M.Sc.", "BT", 2027), rows, drive).isPresent());
        assertTrue(EligibilityRules.matchingRow(student(TAT_REGDNO, null, "M.TECH.", "CSAIML", 2027), rows, drive).isEmpty());
        assertTrue(EligibilityRules.matchingRow(student(TAT_REGDNO, null, "B.TECH.", "CSE", 2027), rows, drive).isEmpty());
        assertTrue(EligibilityRules.matchingRow(student(TAT_REGDNO, null, "B.TECH.", "CSAIML", 2028), rows, drive).isEmpty());
    }

    @Test
    void oldRowsKeepTheirMeaning() {
        Student unknownMba = student(OTHER_REGDNO, null, "MBA", "MBA", 2026);
        assertTrue(EligibilityRules.matches(unknownMba, row(null, "MBA", "MBA", 2026L), new Drive()));
        assertFalse(EligibilityRules.matches(unknownMba, row(null, "MBA", "MBA", 2025L), new Drive()));
        // No course recorded: branch only.
        assertTrue(EligibilityRules.matches(student(TAT_REGDNO, null, "M.TECH.", "CSE", 2020), row(null, null, "CSE", 2026L), new Drive()));
    }

    @Test
    void missingMarkDoesNotMeetAMinimum() {
        Drive d = Drive.builder().minTenthPercent(new BigDecimal("60")).build();
        assertTrue(EligibilityRules.meetsMarks(StudentCareer.builder().tenthPercentage(new BigDecimal("60.0")).build(), d));
        assertFalse(EligibilityRules.meetsMarks(StudentCareer.builder().tenthPercentage(new BigDecimal("59.99")).build(), d));
        assertFalse(EligibilityRules.meetsMarks(null, d));
        assertTrue(EligibilityRules.meetsMarks(null, new Drive()));
    }

    @Test
    void describesWholePartialAndOldSelections() {
        List<ProgramGroup> g = ProgramCatalog.describe(List.of(row(null, "B.Tech", "IT", 2026L), row(TACT, "MBA", "MBA", 2027L),
                row(TAT, "MBA", "MBA", 2027L), row(TAT, "B.Tech", "MECH", 2027L), row(TAT, "B.Tech", "CSE", 2027L)), null);
        assertEquals(List.of("TAT", "TAT", "TACT"), g.stream().limit(3).map(ProgramGroup::getInstitution).toList());
        assertNull(g.get(3).getInstitution());
        assertFalse(g.get(0).isAllBranches());
        assertEquals("Mechanical", g.get(0).getBranches().get(1).getLabel());
        assertTrue(g.get(1).isAllBranches());
        assertFalse(g.get(3).isAllBranches());
    }
}
