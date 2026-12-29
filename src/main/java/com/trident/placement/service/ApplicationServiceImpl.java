package com.trident.placement.service;

import com.trident.placement.dto.ApplicationDTO;
import com.trident.placement.entity.Application;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.DriveEligibility;
import com.trident.placement.entity.Student;
import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.enums.DriveStatus;
import com.trident.placement.repository.ApplicationRepository;
import com.trident.placement.repository.DriveRepository;
import com.trident.placement.repository.EligibleDriveRepository;
import com.trident.placement.repository.StudentCgpaRepository;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.repository.RoundShortlistRepository;
import com.trident.placement.service.ShortlistService;
import com.trident.placement.entity.RoundShortlist;
import com.trident.placement.enums.ShortlistStatus;
import com.trident.placement.service.eligibility.EligibilityRules;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class ApplicationServiceImpl implements ApplicationService {

    private final ApplicationRepository  applicationRepository;
    private final StudentRepository      studentRepository;
    private final DriveRepository        driveRepository;
    private final EligibleDriveRepository eligibleDriveRepository;
    private final StudentCgpaRepository  studentCgpaRepository;
    private final com.trident.placement.repository.StudentCareerRepository studentCareerRepository;
    private final RoundShortlistRepository roundShortlistRepository;
    private final ShortlistService shortlistService;

    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd-MM-yy");

    @Override
    public List<ApplicationDTO> getStudentApplications(String regdno) {
        return applicationRepository
                .findByRegdnoOrderByAppliedDateDesc(regdno)
                .stream()
                .map(this::toDTO)
                .collect(Collectors.toList());
    }

    @Override
    public List<ApplicationDTO> getStudentApplicationsByStatus(String regdno, String status) {
        ApplicationStatus appStatus =
                ApplicationStatus.valueOf(status.toUpperCase());
        return applicationRepository
                .findByRegdnoAndStatus(regdno, appStatus)
                .stream()
                .map(this::toDTO)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public ApplicationDTO applyToDrive(String frontendRegdno, Long driveId) {

        // ── 1. Resolve the authenticated student from DB ───────────────────────
        String email = SecurityContextHolder.getContext().getAuthentication().getName();

        Student student = studentRepository.findByMsUserPrincipalName(email)
                .or(() -> studentRepository.findByEmail(email))
                .orElseThrow(() -> new RuntimeException("Authenticated student not found in DB"));

        String actualRegdno = student.getRegdno();

        // ── 2. Prevent duplicate applications ─────────────────────────────────
        if (applicationRepository.existsApplication(actualRegdno, driveId)) {
            throw new RuntimeException("You have already applied to this drive");
        }

        // ── 3. Load the drive ─────────────────────────────────────────────────
        Drive drive = driveRepository.findById(driveId)
                .orElseThrow(() -> new RuntimeException("Drive not found"));

        // ── 4. Eligibility check (pre-computed table first; real-time fallback) ─
        boolean eligible = eligibleDriveRepository.existsByRegdnoAndDriveId(actualRegdno, driveId);

        if (!eligible) {
            log.debug("Student {} not in ELIGIBLE_DRIVES for drive {}. Running real-time check...",
                    actualRegdno, driveId);
            String reason = ineligibleReason(student, drive);
            if (reason != null) throw new RuntimeException(reason);
            log.info("Real-time check PASSED for student={} drive={}", actualRegdno, driveId);
        }

        // ── 5. Drive must be OPEN and deadline not passed ─────────────────────
        if (drive.getStatus() != DriveStatus.OPEN) {
            throw new RuntimeException("This drive is currently closed");
        }
        if (drive.getLastDate().isBefore(LocalDate.now())) {
            throw new RuntimeException("Application deadline has passed for this drive");
        }

        // ── 6. Save application ───────────────────────────────────────────────
        Application application = Application.builder()
                .regdno(actualRegdno)
                .drive(drive)
                .appliedDate(LocalDate.now())
                .status(ApplicationStatus.APPLIED)
                .build();

        Application savedApplication = applicationRepository.save(application);

        // ── 7. Initialize Shortlist Rounds ────────────────────────────────────
        List<String> eliminationRounds = shortlistService.getAvailableRounds(driveId);
        if (!eliminationRounds.isEmpty()) {
            List<RoundShortlist> roundRecords = new java.util.ArrayList<>();
            for (String round : eliminationRounds) {
                RoundShortlist record = RoundShortlist.builder()
                        .drive(drive)
                        .application(savedApplication)
                        .round(round)
                        .status(ShortlistStatus.PENDING)
                        .build();
                roundRecords.add(record);
            }
            roundShortlistRepository.saveAll(roundRecords);
            log.info("Initialized {} empty shortlist rounds for application {}", eliminationRounds.size(), savedApplication.getId());
        }

        log.info("Application submitted: student={} drive={} ({})",
                actualRegdno, driveId, drive.getCompanyName());
        return toDTO(savedApplication);
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /**
     * Used when the student is not in ELIGIBLE_DRIVES. Same rule as everywhere else (EligibilityRules)
     * plus the drive's CGPA minimum. Old drives without eligibility rows are not limited by program.
     *
     * @return why the student cannot apply, or null when they can
     */
    private String ineligibleReason(Student student, Drive drive) {
        List<DriveEligibility> rows = drive.getEligibilityRows() == null ? List.of() : drive.getEligibilityRows();
        DriveEligibility row = EligibilityRules.matchingRow(student, rows, drive).orElse(null);
        if (row == null && !rows.isEmpty()) {
            return "You are not eligible: this drive is not open to your institution, program, branch or pass-out year.";
        }
        // Drives saved without a batch keep the "third year or later" safeguard they always had.
        if ((row == null || !EligibilityRules.checksYear(row, drive)) && !CgpaEligibilityService.admittedThreeYearsAgo(student)) {
            return "You are not eligible: this drive is open to final-year students only.";
        }
        if (!EligibilityRules.meetsMarks(studentCareerRepository.findByRegdno(student.getRegdno()).orElse(null), drive)) {
            return "You are not eligible: your 10th, 12th, diploma or graduation marks do not meet this drive's minimum, or are not recorded.";
        }
        BigDecimal cgpa = studentCgpaRepository.findByRegdno(student.getRegdno()).map(c -> c.getCgpa()).orElse(null);
        if (cgpa == null) {
            return "You are not eligible: your CGPA is not available yet. Contact the placement office.";
        }
        if (drive.getMinimumCgpa() != null && cgpa.compareTo(drive.getMinimumCgpa()) < 0) {
            return "You are not eligible: your CGPA does not meet the minimum requirement of " +
                    drive.getMinimumCgpa() + " for this drive.";
        }
        return null;
    }

    private ApplicationDTO toDTO(Application app) {
        return ApplicationDTO.builder()
                .id(app.getId())
                .regdno(app.getRegdno())
                .driveId(app.getDrive().getId())
                .companyName(app.getDrive().getCompanyName())
                .role(app.getDrive().getRole())
                .appliedDate(app.getAppliedDate().format(DATE_FMT))
                .status(app.getStatus().name())
                .build();
    }
}