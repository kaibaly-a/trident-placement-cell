package com.trident.placement.service.eligibility;

import com.trident.placement.dto.admin.DriveCreateRequest;
import com.trident.placement.dto.admin.DriveUpdateRequest;
import com.trident.placement.dto.admin.EligibilityDtos.ProgramSelection;
import com.trident.placement.dto.admin.PublishDriveRequest;
import com.trident.placement.entity.*;
import com.trident.placement.enums.DriveStatus;
import com.trident.placement.enums.DriveType;
import com.trident.placement.enums.Institution;
import com.trident.placement.repository.*;
import com.trident.placement.service.AdminDriveServiceImpl;
import com.trident.placement.service.CgpaEligibilityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Create, publish, update and the student's drive list, all through the shared rule. */
class DriveEligibilityFlowTest {

    private final AdminDriveRepository drives = mock(AdminDriveRepository.class);
    private final EligibleDriveRepository assigned = mock(EligibleDriveRepository.class);
    private final DriveEligibilityRepository rowsRepo = mock(DriveEligibilityRepository.class);
    private final StudentRepository students = mock(StudentRepository.class);
    private final StudentCareerRepository careers = mock(StudentCareerRepository.class);
    private final DriveJDRepository jds = mock(DriveJDRepository.class);
    private final List<DriveEligibility> rows = new ArrayList<>();
    private final List<EligibleDrive> published = new ArrayList<>();
    private AdminDriveServiceImpl service;
    private CgpaEligibilityService cgpa;
    private final com.trident.placement.service.student.StudentNotificationService notifications = mock(com.trident.placement.service.student.StudentNotificationService.class);

    @BeforeEach
    void setUp() {
        EligibilityMatcher matcher = new EligibilityMatcher(students, careers, rowsRepo);
        when(drives.save(any())).thenAnswer(i -> {
            Drive d = i.getArgument(0);
            d.setId(1L);
            d.setCreatedAt(LocalDateTime.now());
            return d;
        });
        when(rowsRepo.saveAll(any())).thenAnswer(i -> {
            ((Iterable<DriveEligibility>) i.getArgument(0)).forEach(rows::add);
            return rows;
        });
        when(rowsRepo.findByDriveId(any())).thenAnswer(i -> List.copyOf(rows));
        doAnswer(i -> { rows.clear(); return null; }).when(rowsRepo).deleteByDriveId(any());
        when(assigned.saveAll(any())).thenAnswer(i -> {
            ((Iterable<EligibleDrive>) i.getArgument(0)).forEach(published::add);
            return published;
        });
        when(students.findByDegreeYop(2027L)).thenReturn(List.of(
                student("A", "TAT", "MBA", "MBA"), student("B", "TACT", "MBA", "MBA"), student("C", null, "B.TECH.", "CSE")));
        cgpa = new CgpaEligibilityService(students, mock(StudentCgpaRepository.class), careers, matcher, assigned, drives, null, null);
        service = new AdminDriveServiceImpl(drives, mock(AdminApplicationRepository.class), assigned, jds, rowsRepo, students, careers,
                mock(CgpaEligibilityService.class), matcher, notifications);
    }

    private static Student student(String regdno, String college, String course, String branch) {
        return Student.builder().regdno(regdno).collegeName(college).course(course).branchCode(branch).degreeYop(2027L).build();
    }

    private static DriveCreateRequest.DriveCreateRequestBuilder request() {
        return DriveCreateRequest.builder().companyName("Example").role("Role").driveType("ON_CAMPUS").lpaPackage(BigDecimal.ONE)
                .minimumCgpa(BigDecimal.ONE).lastDate(LocalDate.now().plusDays(5)).passoutYear(2027L).aboutCompany("About");
    }

    private Drive draft() {
        Drive d = Drive.builder().id(1L).companyName("Example").role("Role").driveType(DriveType.ON_CAMPUS).status(DriveStatus.DRAFT)
                .lastDate(LocalDate.now().plusDays(5)).passoutYear(2027L).build();
        when(drives.findById(1L)).thenReturn(Optional.of(d));
        return d;
    }

    @Test
    void createStoresInstitutionPerRowAndDerivesTheJdLists() {
        var response = service.createDrive(request().eligiblePrograms(List.of(
                new ProgramSelection("TACT", "MBA", null), new ProgramSelection("TAT", "M.Tech", null))).build());
        assertEquals(9, rows.size());
        assertEquals(1, rows.stream().filter(r -> r.getInstitution() == Institution.TACT && r.getBranchCode().equals("MBA")).count());
        assertTrue(rows.stream().noneMatch(r -> r.getInstitution() == Institution.TAT && r.getBranchCode().equals("MBA")));
        assertEquals(2, response.getEligiblePrograms().size());
        verify(jds).save(argThat(j -> j.getAllowedCourses().equals("M.Tech|MBA")));
    }

    @Test
    void oldRequestFormatStillWorksAndEmptyEligibilityIsRejected() {
        service.createDrive(request().eligibleBranches(List.of("CSE", "ETC")).allowedCourses(List.of("B.Tech")).build());
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(r -> r.getInstitution() == null));
        assertThrows(IllegalArgumentException.class, () -> service.createDrive(request().build()));
        assertThrows(IllegalArgumentException.class, () -> service.createDrive(request().eligiblePrograms(List.of()).build()));
    }

    @Test
    void previewAndPublishOnlyReachTheChosenInstitution() {
        draft();
        rows.add(DriveEligibility.builder().institution(Institution.TACT).course("MBA").branchCode("MBA").passoutYear(2027L).build());
        assertEquals(List.of("B"), service.getEligibleStudentPreviews(1L).stream().map(p -> p.getRegdno()).toList());
        PublishDriveRequest wrong = new PublishDriveRequest();
        wrong.setSelectedRegdnos(List.of("A", "B"));
        assertThrows(IllegalArgumentException.class, () -> service.publishDrive(1L, wrong));
        assertTrue(published.isEmpty());
        verifyNoInteractions(notifications);
        service.publishDrive(1L, new PublishDriveRequest());
        verify(notifications).driveAvailable(1L, List.of("B"));
        assertEquals(List.of("B"), published.stream().map(EligibleDrive::getRegdno).toList());
    }

    @Test
    void updateReplacesProgramsAndRefusesToMixFormats() {
        draft();
        rows.add(DriveEligibility.builder().institution(Institution.TACT).course("MBA").branchCode("MBA").passoutYear(2027L).build());
        DriveUpdateRequest old = new DriveUpdateRequest();
        old.setBranches(List.of("CSE"));
        assertThrows(IllegalArgumentException.class, () -> service.updateDrive(1L, old));
        DriveUpdateRequest r = new DriveUpdateRequest();
        r.setEligiblePrograms(List.of(new ProgramSelection("TAT", "MBA", "MBA")));
        service.updateDrive(1L, r);
        assertEquals(List.of(Institution.TAT), rows.stream().map(DriveEligibility::getInstitution).toList());
    }

    @Test
    void studentListUsesTheRuleAndNeverDropsAnEarlierAssignment() {
        Drive tat = open(10L, Institution.TAT), tact = open(11L, Institution.TACT), other = open(12L, Institution.TAT);
        when(drives.findOpenWithEligibility()).thenReturn(List.of(tat, tact, other));
        when(students.findById("B")).thenReturn(Optional.of(student("B", "TACT", "MBA", "MBA")));
        when(assigned.findEligibleDrivesForStudent("B")).thenReturn(List.of(EligibleDrive.builder().regdno("B").drive(other).build()));
        assertEquals(List.of(11L, 12L), cgpa.getEligibleDrivesForStudent("B").stream().map(Drive::getId).toList());
    }

    private static Drive open(long id, Institution i) {
        return Drive.builder().id(id).passoutYear(2027L).eligibilityRows(List.of(
                DriveEligibility.builder().institution(i).course("MBA").branchCode("MBA").passoutYear(2027L).build())).build();
    }

    @Test
    void deletingADriveRemovesItsJobDescriptionFirst() {
        Drive d = new Drive();
        when(drives.findById(1L)).thenReturn(Optional.of(d));
        service.deleteDrive(1L);
        var order = inOrder(jds, drives);
        order.verify(jds).deleteStepsByDriveId(1L);
        order.verify(jds).deleteByDriveId(1L);
        order.verify(drives).deleteById(1L);

        doThrow(new org.springframework.dao.DataIntegrityViolationException("ORA-02292")).when(drives).flush();
        String message = assertThrows(IllegalStateException.class, () -> service.deleteDrive(1L)).getMessage();
        assertFalse(message.contains("ORA"));

        when(drives.findApplicationCountsByDriveId(1L)).thenReturn(List.<Object[]>of(new Object[]{1L, 0L, 0L}));
        clearInvocations(jds);
        assertThrows(IllegalStateException.class, () -> service.deleteDrive(1L));
        verifyNoInteractions(jds);
    }
}
