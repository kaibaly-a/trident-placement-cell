package com.trident.placement.service;

import com.trident.placement.entity.Drive;
import com.trident.placement.entity.EligibleDrive;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentCareer;
import com.trident.placement.entity.StudentCgpa;
import com.trident.placement.repository.EligibleDriveRepository;
import com.trident.placement.repository.AdminDriveRepository;
import com.trident.placement.repository.StudentCareerRepository;
import com.trident.placement.repository.StudentCgpaRepository;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.bput.BputCgpaService;
import com.trident.placement.service.bput.BputException;
import com.trident.placement.service.eligibility.EligibilityMatcher;
import com.trident.placement.service.eligibility.EligibilityRules;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Core service for CGPA-based drive eligibility.
 *
 * TWO responsibilities:
 *
 * 1. CGPA Refresh (admin-triggered, runs once per semester):
 *    Admin clicks "Refresh CGPA" → fetches all students' CGPAs from BPUT
 *    → stores in student_cgpa table.
 *
 * 2. Eligibility Assignment (runs when drive is posted):
 *    Uses stored CGPA from student_cgpa table (no BPUT call)
 *    → compares with drive.minimumCgpa
 *    → inserts into eligible_drives table WITH branchCode populated.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CgpaEligibilityService {

    private final StudentRepository studentRepository;
    private final StudentCgpaRepository studentCgpaRepository;
    private final StudentCareerRepository studentCareerRepository;
    private final EligibilityMatcher eligibilityMatcher;
    private final EligibleDriveRepository eligibleDriveRepository;
    private final AdminDriveRepository adminDriveRepository;
    private final BputCgpaService bputCgpaService;
    private final SessionCalculator sessionCalculator;

    // ── DTO returned by getStoredCgpaInfo() ──────────────────────────────────

    @Data
    @Builder
    @AllArgsConstructor
    public static class StudentCgpaInfo {
        private String regdno;
        private String cgpa;           // "8.45" or "Not fetched yet"
        private String lastFetchedAt;  // "23-03-2026 14:30" or "Never"
        private boolean hasCgpa;
    }

    /** So many students in a row without an answer from BPUT mean that its website is down. */
    static final int STOP_AFTER = 5;

    private static final DateTimeFormatter DT_FMT = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm");

    // ── 1. CGPA REFRESH (admin-triggered) ────────────────────────────────────

    /**
     * Fetches CGPA for ALL students from BPUT and stores in student_cgpa table.
     *
     * Runs asynchronously — admin API responds immediately.
     * This can take a long time (3-5 seconds per student × number of students).
     *
     * Always overwrites existing CGPA records with fresh data.
     * Call this once per semester after results are published on BPUT.
     */
    @Async("cgpaTaskExecutor")
    public void refreshAllStudentCgpa() {
        log.info("========== CGPA BULK REFRESH STARTED — 4th-year students (2021+ batch) only ==========");

        List<Student> allStudents = studentRepository.findFinalYearStudents();
        log.info("Total eligible students to refresh CGPA: {}", allStudents.size());

        int success = 0;
        int failed  = 0;
        int skipped = 0;
        int unavailable = 0;

        for (Student student : allStudents) {
            if (student.getRegdno() == null || student.getRegdno().isBlank()) {
                skipped++;
                continue;
            }

            try {
                storeCgpa(student.getRegdno(), fetchCgpaForStudent(student));
                success++;
                unavailable = 0;
            } catch (Exception e) {
                log.warn("CGPA of {} not refreshed: {}", student.getRegdno(), e.getMessage());
                failed++;
                unavailable = e instanceof BputException b && b.isUnavailable() ? unavailable + 1 : 0;
                if (unavailable == STOP_AFTER) {
                    log.error("CGPA refresh stopped: the BPUT results website is not responding");
                    break;
                }
            }
        }

        log.info("========== CGPA BULK REFRESH COMPLETE ==========");
        log.info("Success: {}, Failed: {}, Skipped: {}", success, failed, skipped);
    }

    /**
     * Refreshes CGPA for a single student.
     * Used when one student's result was updated after bulk refresh.
     */
    @Async("cgpaTaskExecutor")
    public void refreshSingleStudentCgpa(String regdno) {
        Student student = studentRepository.findById(regdno)
                .orElseThrow(() -> new RuntimeException("Student not found: " + regdno));

        try {
            BigDecimal cgpa = fetchCgpaForStudent(student);
            storeCgpa(regdno, cgpa);
            log.info("CGPA refreshed for {}: {}", regdno, cgpa);
        } catch (BputException e) {
            log.warn("CGPA of {} not refreshed: {}", regdno, e.getMessage());
        }
    }

    // ── 2. ELIGIBILITY ASSIGNMENT (called when drive is posted) ──────────────

    /**
     * Schedules {@link #assignEligibleStudents(Drive)} after the current transaction
     * commits so DRIVES / DRIVE_ELIGIBILITY rows are visible to the async worker.
     */
    public void scheduleAssignEligibleStudentsAfterCommit(Long driveId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            log.warn("No active transaction — scheduling eligibility immediately for drive {}", driveId);
            Drive drive = adminDriveRepository.findById(driveId).orElse(null);
            if (drive != null) {
                assignEligibleStudents(drive);
            }
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                Drive drive = adminDriveRepository.findById(driveId).orElse(null);
                if (drive != null) {
                    assignEligibleStudents(drive);
                }
            }
        });
    }

    /**
     * Entry point — runs after the drive transaction commits (see AdminDriveServiceImpl).
     * Loads the drive fresh so DRIVE_ELIGIBILITY rows are visible — avoids async races.
     */
    @Async("cgpaTaskExecutor")
    public void assignEligibleStudents(Drive drive) {
        if (drive == null) {
            log.warn("assignEligibleStudents: drive is null — skipping");
            return;
        }
        assignEligibleStudentsInternal(drive);
    }

    /**
     * Records in ELIGIBLE_DRIVES every student who satisfies EligibilityRules and has a stored CGPA
     * of at least the drive's minimum.
     */
    private void assignEligibleStudentsInternal(Drive drive) {
        List<EligibilityMatcher.Match> matches = eligibilityMatcher.findMatching(drive);
        if (matches.isEmpty()) {
            log.warn("Drive id={}: no student matches its eligible programs, year and marks", drive.getId());
            return;
        }

        Map<String, BigDecimal> cgpa = new HashMap<>();
        List<String> regdnos = matches.stream().map(m -> m.student().getRegdno()).toList();
        for (int i = 0; i < regdnos.size(); i += 900) {   // Oracle: at most 1000 values per IN list
            studentCgpaRepository.findByRegdnoIn(regdnos.subList(i, Math.min(i + 900, regdnos.size())))
                    .forEach(c -> cgpa.put(c.getRegdno(), c.getCgpa()));
        }
        Set<String> assigned = eligibleDriveRepository.findByDriveId(drive.getId()).stream()
                .map(EligibleDrive::getRegdno).collect(Collectors.toSet());

        List<EligibleDrive> toInsert = new ArrayList<>();
        for (EligibilityMatcher.Match m : matches) {
            Student s = m.student();
            BigDecimal score = cgpa.get(s.getRegdno());
            if (assigned.contains(s.getRegdno()) || score == null
                    || (drive.getMinimumCgpa() != null && score.compareTo(drive.getMinimumCgpa()) < 0)) continue;
            // Old rows without a batch keep the "third year or later" safeguard they always had.
            if (!EligibilityRules.checksYear(m.row(), drive) && !admittedThreeYearsAgo(s)) continue;
            toInsert.add(EligibleDrive.builder()
                    .regdno(s.getRegdno())
                    .drive(drive)
                    .branchCode(s.getBranchCode() == null ? "" : s.getBranchCode().trim().toUpperCase(java.util.Locale.ROOT))
                    .build());
        }
        if (!toInsert.isEmpty()) saveEligibleDrivesBatch(toInsert);

        log.info("Drive {} eligibility done: {} matched, {} newly assigned", drive.getId(), matches.size(), toInsert.size());
    }

    /** False when the admission year is missing or not a number. */
    static boolean admittedThreeYearsAgo(Student s) {
        try {
            return java.time.LocalDate.now().getYear() - Integer.parseInt(s.getAdmissionYear().trim()) >= 3;
        } catch (NumberFormatException | NullPointerException e) {
            return false;
        }
    }

    // ── 3. STUDENT DASHBOARD — fetch eligible drives ──────────────────────────

    /**
     * OPEN drives the student satisfies (EligibilityRules), plus any they were already assigned to,
     * so an assignment made earlier is never lost.
     */
    @Transactional(readOnly = true)
    public List<Drive> getEligibleDrivesForStudent(String regdno) {
        Student student = studentRepository.findById(regdno)
                .orElseThrow(() -> new RuntimeException("Student not found: " + regdno));
        StudentCareer career = studentCareerRepository.findByRegdno(regdno).orElse(null);
        Set<Long> assigned = eligibleDriveRepository.findEligibleDrivesForStudent(regdno).stream()
                .map(e -> e.getDrive().getId()).collect(Collectors.toSet());

        return adminDriveRepository.findOpenWithEligibility().stream()
                .filter(d -> assigned.contains(d.getId())
                        || (EligibilityRules.matchingRow(student, d.getEligibilityRows(), d).isPresent()
                            && EligibilityRules.meetsMarks(career, d)))
                .toList();
    }

    // ── 4. ADMIN VIEW ─────────────────────────────────────────────────────────

    /**
     * Returns stored CGPA info for a student — used by admin UI.
     */
    @Transactional(readOnly = true)
    public StudentCgpaInfo getStoredCgpaInfo(String regdno) {
        var record = studentCgpaRepository.findByRegdno(regdno);

        if (record.isEmpty()) {
            return StudentCgpaInfo.builder()
                    .regdno(regdno)
                    .cgpa("Not fetched yet")
                    .lastFetchedAt("Never")
                    .hasCgpa(false)
                    .build();
        }

        StudentCgpa sc = record.get();
        return StudentCgpaInfo.builder()
                .regdno(regdno)
                .cgpa(sc.getCgpa().toPlainString())
                .lastFetchedAt(sc.getUpdatedAt().format(DT_FMT))
                .hasCgpa(true)
                .build();
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /**
     * Calculates the student's CGPA from their BPUT results now. Nothing is saved.
     *
     * @throws BputException when there is no complete result; its message says why
     */
    public BigDecimal fetchCgpaForStudent(Student student) {
        String dob = sessionCalculator.normalizeDob(student.getDob());
        if (dob == null) throw BputException.student("The date of birth is missing or not readable in the college record.");
        Integer admitted = sessionCalculator.admissionYear(student.getAdmissionYear());
        if (admitted == null) throw BputException.student("The admission year is missing or not readable in the college record.");
        return bputCgpaService.cgpa(student.getRegdno().trim(), dob, admitted);
    }

    /**
     * Upsert CGPA — creates new record or updates existing one.
     */
    @Transactional
    public void storeCgpa(String regdno, BigDecimal cgpa) {
        studentCgpaRepository.findByRegdno(regdno).ifPresentOrElse(
                existing -> {
                    existing.setCgpa(cgpa);
                    existing.setUpdatedAt(java.time.LocalDateTime.now());
                    studentCgpaRepository.save(existing);
                },
                () -> studentCgpaRepository.save(
                        StudentCgpa.builder()
                                .regdno(regdno)
                                .cgpa(cgpa)
                                .build()));
    }

    @Transactional
    public void saveEligibleDrivesBatch(List<EligibleDrive> records) {
        eligibleDriveRepository.saveAll(records);
    }
}