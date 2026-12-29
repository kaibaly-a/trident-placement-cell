package com.trident.placement.service;

import com.trident.placement.dto.admin.DriveEditDtos.*;
import com.trident.placement.dto.admin.EligibilityDtos.ProgramSelection;
import com.trident.placement.entity.*;
import com.trident.placement.enums.*;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.*;
import com.trident.placement.service.eligibility.EligibilityMatcher;
import com.trident.placement.service.student.StudentNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DriveEditServiceTest {

    private static final LocalDate NEXT_WEEK = LocalDate.now().plusDays(7);

    private final AdminDriveRepository drives = mock(AdminDriveRepository.class);
    private final DriveJDRepository jds = mock(DriveJDRepository.class);
    private final DriveEligibilityRepository rowsRepo = mock(DriveEligibilityRepository.class);
    private final EligibleDriveRepository assigned = mock(EligibleDriveRepository.class);
    private final AdminApplicationRepository applications = mock(AdminApplicationRepository.class);
    private final RoundShortlistRepository results = mock(RoundShortlistRepository.class);
    private final StudentRepository students = mock(StudentRepository.class);
    private final StudentCgpaRepository cgpas = mock(StudentCgpaRepository.class);
    private final DriveChangeRepository history = mock(DriveChangeRepository.class);
    private final StudentNotificationService notifications = mock(StudentNotificationService.class);
    private final DriveEditService service = new DriveEditService(drives, jds, rowsRepo, assigned, applications, results,
            students, cgpas, history, new EligibilityMatcher(students, mock(StudentCareerRepository.class), rowsRepo), notifications);

    private final Drive drive = Drive.builder().id(1L).companyName("Example").role("Role").driveType(DriveType.ON_CAMPUS)
            .status(DriveStatus.OPEN).lpaPackage(new BigDecimal("6.50")).minimumCgpa(new BigDecimal("7.00")).passoutYear(2027L)
            .eligibleCourse("MBA").lastDate(NEXT_WEEK).description("About").updatedAt(LocalDateTime.of(2026, 1, 1, 0, 0)).build();
    private final DriveJD jd = DriveJD.builder().drive(drive).aboutCompany("About").requiredSkills("Java|SQL").build();
    private final List<Application> apps = new ArrayList<>();
    private final List<RoundShortlist> recorded = new ArrayList<>();

    /** A-E are TACT MBA students with CGPA 6, 7, 8, 9 and none. A and E are not on the list; D was left out by the TPO. */
    @BeforeEach
    void setUp() {
        for (String s : List.of("Aptitude", "Technical Interview")) jd.getSelectionSteps().add(step(s, true));
        jd.getSelectionSteps().add(step("Document check", false));
        when(drives.findById(1L)).thenReturn(Optional.of(drive));
        when(drives.findLockedById(1L)).thenReturn(Optional.of(drive));
        when(jds.findByDriveIdWithSteps(1L)).thenReturn(Optional.of(jd));
        when(rowsRepo.findByDriveId(1L)).thenReturn(List.of(DriveEligibility.builder().drive(drive).institution(Institution.TACT)
                .course("MBA").branchCode("MBA").passoutYear(2027L).build()));
        when(applications.findByDriveId(1L)).thenReturn(apps);
        when(results.findByDriveId(1L)).thenReturn(recorded);
        List<Student> people = List.of(student("A"), student("B"), student("C"), student("D"), student("E"));
        when(students.findByDegreeYop(2027L)).thenReturn(people);
        when(students.findAllById(any())).thenAnswer(i -> people.stream()
                .filter(s -> ((Collection<?>) i.getArgument(0)).contains(s.getRegdno())).toList());
        when(cgpas.findByRegdnoIn(any())).thenReturn(List.of(cgpa("A", 6), cgpa("B", 7), cgpa("C", 8), cgpa("D", 9)));
        when(assigned.findByDriveId(1L)).thenReturn(List.of(listed("B"), listed("C")));
    }

    private static DriveJDSelectionStep step(String d, boolean elimination) {
        return DriveJDSelectionStep.builder().description(d).eliminationRound(elimination).build();
    }

    private static Student student(String regdno) {
        return Student.builder().regdno(regdno).name("Student " + regdno).collegeName("TACT").course("MBA").branchCode("MBA").degreeYop(2027L).build();
    }

    private static StudentCgpa cgpa(String regdno, int value) {
        StudentCgpa c = new StudentCgpa();
        c.setRegdno(regdno);
        c.setCgpa(BigDecimal.valueOf(value));
        return c;
    }

    private static EligibleDrive listed(String regdno) {
        return EligibleDrive.builder().regdno(regdno).build();
    }

    private Application applied(String regdno, ApplicationStatus status) {
        Application a = Application.builder().id((long) apps.size() + 1).regdno(regdno).drive(drive).status(status).build();
        apps.add(a);
        return a;
    }

    private Form form(Consumer<Form> change) {
        Form f = service.state(1L).getForm();
        change.accept(f);
        return f;
    }

    private Preview preview(Consumer<Form> change) {
        return service.preview(1L, form(change));
    }

    private SaveResult save(Consumer<Form> change, boolean notify) {
        return service.save(1L, new SaveRequest(form(change), service.state(1L).getVersion(), notify), "tpo");
    }

    private static List<String> ids(List<StudentRef> l) {
        return l.stream().map(StudentRef::getRegdno).toList();
    }

    private void refused(HttpStatus status, Consumer<Form> change) {
        assertEquals(status, assertThrows(ApiException.class, () -> save(change, true)).getStatus());
        verify(drives, never()).save(any());
        verifyNoInteractions(notifications);
    }

    @Test
    void anUntouchedFormOrOnlyADifferentSpellingIsNotAChange() {
        assertTrue(preview(f -> {
            f.setLpaPackage(new BigDecimal("6.5"));
            f.setMinimumCgpa(new BigDecimal("7"));
            f.setCompanyName(" Example ");
            f.setRequiredSkills(List.of("Java", "", " SQL "));
            f.setEligiblePrograms(List.of(new ProgramSelection("TACT", "MBA", null)));
        }).getChanges().isEmpty());
        refused(HttpStatus.BAD_REQUEST, f -> { });
    }

    @Test
    void aNewDriveDateIsSavedRecordedAndSentToApplicantsStillInTheProcess() {
        drive.setDriveDate(LocalDate.of(2099, 1, 2));
        applied("B", ApplicationStatus.SHORTLISTED);
        applied("C", ApplicationStatus.REJECTED);
        Consumer<Form> change = f -> f.setDriveDate(LocalDate.of(2099, 1, 5));
        assertTrue(preview(change).isNotifyByDefault());
        when(notifications.driveUpdated(any(), any(), any())).thenReturn(1);
        assertEquals(1, save(change, true).getNotified());
        assertEquals(LocalDate.of(2099, 1, 5), drive.getDriveDate());
        verify(notifications).driveUpdated(1L, List.of("B"), "Drive date: 05 Jan 2099 (was 02 Jan 2099)");
        verify(history).saveAll(argThat(l -> {
            DriveChange c = ((List<DriveChange>) l).get(0);
            return "02 Jan 2099".equals(c.getOldValue()) && "05 Jan 2099".equals(c.getNewValue()) && "tpo".equals(c.getActor());
        }));
        verify(assigned, never()).deleteByDriveIdAndRegdnos(any(), any());
        verify(jds, never()).save(any());
    }

    @Test
    void aNewLastDateGoesToTheWholeListAndASmallFixIsNotSentByDefault() {
        applied("B", ApplicationStatus.APPLIED);
        assertEquals(2, preview(f -> f.setLastDate(NEXT_WEEK.plusDays(3))).getAudience());
        Preview fix = preview(f -> f.setAboutCompany("About us"));
        assertFalse(fix.isNotifyByDefault());
        assertEquals(1, fix.getAudience());
        save(f -> f.setAboutCompany("About us"), false);
        verifyNoInteractions(notifications);
        assertEquals("About us", drive.getDescription());
        assertEquals("About us", jd.getAboutCompany());
        assertEquals("Java|SQL", jd.getRequiredSkills());
    }

    @Test
    void aHigherCutoffRemovesOnlyStudentsWhoNoLongerQualifyAndHaveNotApplied() {
        Preview p = preview(f -> f.setMinimumCgpa(new BigDecimal("8.5")));
        assertEquals(List.of("B", "C"), ids(p.getRemoved()));
        applied("B", ApplicationStatus.APPLIED);
        p = preview(f -> f.setMinimumCgpa(new BigDecimal("8.5")));
        assertEquals(List.of("C"), ids(p.getRemoved()));
        assertEquals(1, p.getApplicantsKept());
        save(f -> f.setMinimumCgpa(new BigDecimal("8.5")), false);
        verify(assigned).deleteByDriveIdAndRegdnos(1L, List.of("C"));
        verify(assigned, never()).deleteByDriveId(any());
    }

    @Test
    void aLowerCutoffAddsNewStudentsButNotTheOneTheTpoLeftOut() {
        assertEquals(List.of("A"), ids(preview(f -> f.setMinimumCgpa(new BigDecimal("6"))).getAdded()));
        save(f -> f.setMinimumCgpa(new BigDecimal("6")), false);
        verify(notifications).driveAvailable(1L, List.of("A"));
        assertEquals("6", jd.getCgpaCutoff());
    }

    @Test
    void editingADraftDoesNotTouchStudents() {
        drive.setStatus(DriveStatus.DRAFT);
        Preview p = preview(f -> { f.setMinimumCgpa(BigDecimal.ONE); f.setLastDate(NEXT_WEEK.plusDays(1)); });
        assertTrue(p.getAdded().isEmpty());
        assertEquals(0, p.getAudience());
    }

    private static Consumer<Form> steps(String... names) {
        return f -> f.setSelectionProcess(Arrays.stream(names).map(n -> new Step(n, true)).toList());
    }

    @Test
    void roundsWithResultsAreLockedAndTheOthersCanChange() {
        Application a = applied("B", ApplicationStatus.APPLIED);
        recorded.add(RoundShortlist.builder().application(a).round("TECHNICAL_INTERVIEW").status(ShortlistStatus.PENDING).build());
        assertEquals(0, service.state(1L).getLockedRounds()); // created on applying, no result yet
        recorded.add(RoundShortlist.builder().application(a).round("APTITUDE").status(ShortlistStatus.PASSED).build());
        assertEquals(1, service.state(1L).getLockedRounds());
        refused(HttpStatus.CONFLICT, steps("Online test", "Technical Interview"));
        refused(HttpStatus.CONFLICT, steps("Technical Interview", "Aptitude"));
        refused(HttpStatus.CONFLICT, steps("GD", "Aptitude", "Technical Interview"));
        refused(HttpStatus.CONFLICT, steps());
        refused(HttpStatus.BAD_REQUEST, steps("Aptitude", "HR", "hr"));
        refused(HttpStatus.BAD_REQUEST, steps("Aptitude", "Final result"));
        save(steps("Aptitude", "PI", "HR"), false);
        verify(results).deletePendingByDriveIdAndRounds(1L, Set.of("TECHNICAL_INTERVIEW"));
        assertEquals(List.of("Aptitude", "PI", "HR"), jd.getSelectionSteps().stream().map(DriveJDSelectionStep::getDescription).toList());
    }

    @Test
    void badValuesAndStaleFormsAreRefused() {
        refused(HttpStatus.BAD_REQUEST, f -> f.setLastDate(LocalDate.now().minusDays(1)));
        refused(HttpStatus.BAD_REQUEST, f -> f.setLastDate(null));
        refused(HttpStatus.BAD_REQUEST, f -> f.setCompanyName(" "));
        refused(HttpStatus.BAD_REQUEST, f -> f.setDriveType("OTHER"));
        refused(HttpStatus.BAD_REQUEST, f -> f.setMinimumCgpa(new BigDecimal("11")));
        refused(HttpStatus.BAD_REQUEST, f -> f.setLpaPackage(new BigDecimal("6.555")));
        refused(HttpStatus.BAD_REQUEST, f -> f.setEligiblePrograms(List.of()));
        refused(HttpStatus.BAD_REQUEST, f -> f.setRole("é".repeat(76)));
        var stale = new SaveRequest(form(f -> f.setRole("New")), "2020-01-01T00:00", true);
        assertEquals(HttpStatus.CONFLICT, assertThrows(ApiException.class, () -> service.save(1L, stale, "tpo")).getStatus());
        // A drive that is already over can still be corrected.
        drive.setLastDate(LocalDate.now().minusDays(9));
        assertEquals(1, preview(f -> f.setRole("New")).getChanges().size());
    }
}
