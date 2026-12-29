package com.trident.placement.service.shortlist;

import com.trident.placement.dto.admin.RoundImportDtos.*;
import com.trident.placement.entity.*;
import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.enums.ShortlistStatus;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.*;
import com.trident.placement.service.ShortlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RoundImportServiceTest {

    private final AdminDriveRepository drives = mock(AdminDriveRepository.class);
    private final AdminApplicationRepository applications = mock(AdminApplicationRepository.class);
    private final RoundShortlistRepository results = mock(RoundShortlistRepository.class);
    private final StudentRepository students = mock(StudentRepository.class);
    private final AdminRepository admins = mock(AdminRepository.class);
    private final ShortlistService shortlist = mock(ShortlistService.class);
    private final RoundImportService service = new RoundImportService(drives, applications, results, students, admins, shortlist);

    private final Drive drive = new Drive();
    private final List<Application> apps = new ArrayList<>();
    private final List<RoundShortlist> recorded = new ArrayList<>();
    private final List<RoundShortlist> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        drive.setId(1L);
        when(drives.findById(1L)).thenReturn(Optional.of(drive));
        when(shortlist.getAvailableRounds(1L)).thenReturn(List.of("APTITUDE", "PI"));
        when(applications.findByDriveId(1L)).thenReturn(apps);
        when(results.findByDriveId(1L)).thenReturn(recorded);
        when(results.findByDriveIdAndRound(eq1(), any())).thenAnswer(i -> recorded.stream()
                .filter(r -> r.getRound().equals(i.getArgument(1))).toList());
        when(results.saveAllAndFlush(any())).thenAnswer(i -> {
            ((Iterable<RoundShortlist>) i.getArgument(0)).forEach(saved::add);
            return saved;
        });
        when(admins.findByEmailIgnoreCase("tpo")).thenReturn(Optional.of(new Admin()));
        List<Student> people = new ArrayList<>();
        when(students.findAllById(any())).thenReturn(people);
        for (long i = 1; i <= 5; i++) {
            String regdno = "R" + i;
            apps.add(Application.builder().id(i).regdno(regdno).drive(drive).status(ApplicationStatus.APPLIED).build());
            people.add(Student.builder().regdno(regdno).name("Student " + i).email("s" + i + "@example.edu").build());
        }
    }

    private static Long eq1() {
        return org.mockito.ArgumentMatchers.eq(1L);
    }

    private RoundShortlist record(int app, String round, ShortlistStatus status) {
        RoundShortlist r = RoundShortlist.builder().application(apps.get(app - 1)).round(round).status(status).remarks("old").build();
        recorded.add(r);
        return r;
    }

    private static InputRow row(int line, String regdno, String email, String result) {
        return new InputRow(line, regdno, email, result, null);
    }

    private List<PreviewRow> preview(String round, InputRow... rows) {
        return service.preview(1L, new PreviewRequest(round, List.of(rows)));
    }

    private static List<Outcome> outcomes(List<PreviewRow> rows) {
        return rows.stream().map(PreviewRow::getOutcome).toList();
    }

    @Test
    void eachRowIsClassifiedAndNothingIsSaved() {
        record(2, "APTITUDE", ShortlistStatus.FAILED);
        record(3, "APTITUDE", ShortlistStatus.PASSED);
        apps.get(3).setStatus(ApplicationStatus.APPROVED);
        var p = preview("Aptitude",
                row(1, " r1 ", null, "PASS"), row(2, "R2", null, "Qualified"), row(3, "R3", null, "passed"),
                row(4, "R4", null, "fail"), row(5, "X9", null, "pass"), row(6, "R1", null, "pass"),
                row(7, "R5", null, "Absent"), row(8, "R5", null, ""), row(9, "", null, "pass"));
        assertEquals(List.of(Outcome.READY, Outcome.CHANGE, Outcome.SAME, Outcome.LOCKED, Outcome.UNKNOWN, Outcome.DUPLICATE,
                Outcome.INVALID, Outcome.BLANK, Outcome.UNKNOWN), outcomes(p));
        assertEquals("Student 1", p.get(0).getName());
        verify(results, never()).saveAllAndFlush(any());
    }

    @Test
    void differentResultsForOneStudentMustBeResolved() {
        assertEquals(List.of(Outcome.CONFLICT, Outcome.CONFLICT), outcomes(preview("APTITUDE", row(1, "R1", null, "pass"), row(2, "R1", null, "fail"))));
    }

    @Test
    void emailIsUsedOnlyWithoutARegistrationNumberAndNeverWhenAmbiguous() {
        var p = preview("APTITUDE", row(1, "", "S1@example.edu", "pass"), row(2, "X9", "s2@example.edu", "pass"), row(3, "R3", "s4@example.edu", "pass"));
        assertEquals(List.of(Outcome.READY, Outcome.UNKNOWN, Outcome.READY), outcomes(p));
        assertTrue(p.get(0).isMatchedByEmail());
        assertTrue(p.get(2).getMessage().contains("another applicant"));
        students.findAllById(List.of()).get(4).setEmail("s1@example.edu");
        assertEquals(Outcome.UNKNOWN, preview("APTITUDE", row(1, "", "s1@example.edu", "pass")).get(0).getOutcome());
    }

    @Test
    void passingALaterRoundAfterFailingAnEarlierOneIsPointedOut() {
        record(1, "APTITUDE", ShortlistStatus.FAILED);
        record(2, "APTITUDE", ShortlistStatus.PASSED);
        var p = preview("PI", row(1, "R1", null, "pass"), row(2, "R2", null, "pass"), row(3, "R3", null, "pass"), row(4, "R4", null, "fail"));
        assertTrue(p.get(0).getMessage().contains("Failed APTITUDE"));
        assertNull(p.get(1).getMessage());
        assertTrue(p.get(2).getMessage().contains("no result yet"));
        assertNull(p.get(3).getMessage());
    }

    private ApplyResult apply(boolean replace, ApplyItem... items) {
        return service.apply(1L, new ApplyRequest("APTITUDE", replace, List.of(items)), "tpo");
    }

    private void refused(HttpStatus status, boolean replace, ApplyItem... items) {
        assertEquals(status, assertThrows(ApiException.class, () -> apply(replace, items)).getStatus());
        assertTrue(saved.isEmpty());
    }

    @Test
    void appliesOnlyTheListedStudentsAndRecordsWho() {
        RoundShortlist old = record(2, "APTITUDE", ShortlistStatus.FAILED);
        var r = apply(true, new ApplyItem(1L, "PENDING", "PASSED", " ok "), new ApplyItem(2L, "FAILED", "PASSED", null),
                new ApplyItem(3L, "PENDING", "FAILED", null));
        assertEquals(3, r.getApplied());
        assertEquals(2, r.getPassed());
        assertEquals(1, r.getReplaced());
        assertEquals(3, saved.size());
        assertTrue(saved.stream().allMatch(s -> s.getUpdatedBy() != null && s.getDecidedAt() != null && s.getRound().equals("APTITUDE")));
        assertEquals("ok", saved.get(0).getRemarks());
        assertSame(old, saved.get(1));
        assertNull(old.getRemarks());
        assertTrue(apps.stream().allMatch(a -> a.getStatus() == ApplicationStatus.APPLIED));
    }

    @Test
    void nothingIsSavedWhenAnythingIsWrong() {
        record(2, "APTITUDE", ShortlistStatus.FAILED);
        ApplyItem fine = new ApplyItem(1L, "PENDING", "PASSED", null);
        refused(HttpStatus.CONFLICT, false, fine, new ApplyItem(2L, "FAILED", "PASSED", null)); // not confirmed
        refused(HttpStatus.CONFLICT, true, fine, new ApplyItem(2L, "PENDING", "PASSED", null)); // changed meanwhile
        refused(HttpStatus.BAD_REQUEST, true, fine, new ApplyItem(99L, "PENDING", "PASSED", null)); // other drive
        refused(HttpStatus.BAD_REQUEST, true, fine, fine);
        refused(HttpStatus.BAD_REQUEST, true, fine, new ApplyItem(3L, "PENDING", "PENDING", null));
        refused(HttpStatus.BAD_REQUEST, true, new ApplyItem(1L, "PENDING", "PASSED", "é".repeat(251)));
        apps.get(0).setStatus(ApplicationStatus.REJECTED);
        refused(HttpStatus.CONFLICT, true, fine);
        assertThrows(ApiException.class, () -> service.apply(1L, new ApplyRequest("HR", true, List.of(fine)), "tpo"));
    }

    @Test
    void theTemplateCanBeFilledInAndReadBack() {
        record(2, "APTITUDE", ShortlistStatus.PASSED);
        apps.get(4).setStatus(ApplicationStatus.REJECTED);
        var d = new SpreadsheetReader(DataSize.ofMegabytes(1)).read(service.template(1L, "APTITUDE"), null);
        assertEquals(0, d.getHeaderRow());
        assertEquals(5, d.getRows().size()); // heading + four students; the finalized one is left out
        assertEquals(List.of("R2", "Student 2", "Passed", "old"), d.getRows().get(2));
    }
}
