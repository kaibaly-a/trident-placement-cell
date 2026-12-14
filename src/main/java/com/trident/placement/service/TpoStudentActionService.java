package com.trident.placement.service;

import com.trident.placement.dto.tpo.StudentMgmtDtos.ApplicationItem;
import com.trident.placement.dto.tpo.StudentMgmtDtos.AssignRequest;
import com.trident.placement.dto.tpo.StudentMgmtDtos.AssignResult;
import com.trident.placement.dto.tpo.StudentMgmtDtos.AssignSkip;
import com.trident.placement.dto.tpo.StudentMgmtDtos.Profile;
import com.trident.placement.dto.tpo.StudentMgmtDtos.RoundItem;
import com.trident.placement.dto.tpo.StudentMgmtDtos.TimelineEvent;
import com.trident.placement.dto.tpo.StudentMgmtDtos.UpcomingDrive;
import com.trident.placement.entity.Application;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.DriveEligibility;
import com.trident.placement.entity.EligibleDrive;
import com.trident.placement.entity.RoundShortlist;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentCareer;
import com.trident.placement.entity.StudentCgpa;
import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.enums.DriveStatus;
import com.trident.placement.repository.AdminApplicationRepository;
import com.trident.placement.repository.AdminDriveRepository;
import com.trident.placement.repository.DriveEligibilityRepository;
import com.trident.placement.repository.EligibleDriveRepository;
import com.trident.placement.repository.RoundShortlistRepository;
import com.trident.placement.repository.StudentCareerRepository;
import com.trident.placement.repository.StudentCgpaRepository;
import com.trident.placement.repository.StudentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Detailed student profile and bulk "assign to drive" for the TPO portal.
 *
 * Not available in the current data model (so not returned): resume, skills, certifications
 * and semester-wise results. Semester results are only fetched live from BPUT to compute the
 * CGPA; they are not stored.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TpoStudentActionService {

    private static final int MAX_ASSIGN_BATCH = 500;

    private final StudentRepository studentRepository;
    private final StudentCareerRepository studentCareerRepository;
    private final StudentCgpaRepository studentCgpaRepository;
    private final AdminApplicationRepository adminApplicationRepository;
    private final RoundShortlistRepository roundShortlistRepository;
    private final EligibleDriveRepository eligibleDriveRepository;
    private final DriveEligibilityRepository driveEligibilityRepository;
    private final AdminDriveRepository adminDriveRepository;

    // ══════════════════════════════════════════════════════════════════════════
    // Profile
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public Profile getProfile(String regdno) {
        Student s = studentRepository.findByRegdno(regdno)
                .orElseThrow(() -> new IllegalArgumentException("Student not found: " + regdno));

        StudentCareer career = studentCareerRepository.findByRegdno(regdno).orElse(null);
        StudentCgpa cg = studentCgpaRepository.findByRegdno(regdno).orElse(null);
        List<Application> apps = adminApplicationRepository.findByRegdnoWithDrive(regdno);

        long total = apps.size();
        long active = 0;
        long offers = 0;
        Set<Long> appliedDriveIds = new HashSet<>();
        List<ApplicationItem> appItems = new ArrayList<>();
        List<TimelineEvent> timeline = new ArrayList<>();

        for (Application a : apps) {
            Drive d = a.getDrive();
            ApplicationStatus st = a.getStatus();
            if (st == ApplicationStatus.APPLIED || st == ApplicationStatus.SHORTLISTED) active++;
            if (st == ApplicationStatus.APPROVED) offers++;
            if (d != null) appliedDriveIds.add(d.getId());

            String company = d == null ? "Unknown company" : d.getCompanyName();
            Double lpa = d == null || d.getLpaPackage() == null ? null : d.getLpaPackage().doubleValue();

            List<RoundItem> rounds = new ArrayList<>();
            for (RoundShortlist rs : roundShortlistRepository.findByApplicationId(a.getId())) {
                rounds.add(RoundItem.builder()
                        .round(rs.getRound())
                        .status(rs.getStatus() == null ? null : rs.getStatus().name())
                        .remarks(rs.getRemarks())
                        .decidedAt(rs.getDecidedAt() == null ? null : rs.getDecidedAt().toString())
                        .build());
                if (rs.getDecidedAt() != null) {
                    timeline.add(TimelineEvent.builder()
                            .at(rs.getDecidedAt().toString())
                            .type("ROUND")
                            .title(rs.getRound() + ": " + (rs.getStatus() == null ? "" : rs.getStatus().name()))
                            .detail(company + (isBlank(rs.getRemarks()) ? "" : " - " + rs.getRemarks()))
                            .build());
                }
            }

            appItems.add(ApplicationItem.builder()
                    .applicationId(a.getId())
                    .driveId(d == null ? null : d.getId())
                    .company(company)
                    .role(d == null ? null : d.getRole())
                    .driveType(d == null || d.getDriveType() == null ? null : d.getDriveType().name())
                    .lpa(lpa)
                    .appliedDate(a.getAppliedDate() == null ? null : a.getAppliedDate().toString())
                    .status(st == null ? null : st.name())
                    .updatedAt(a.getUpdatedAt() == null ? null : a.getUpdatedAt().toString())
                    .rounds(rounds)
                    .build());

            if (a.getAppliedDate() != null) {
                timeline.add(TimelineEvent.builder()
                        .at(a.getAppliedDate().atStartOfDay().toString())
                        .type("APPLIED")
                        .title("Applied to " + company)
                        .detail(d == null ? null : d.getRole())
                        .build());
            }
            if (st == ApplicationStatus.APPROVED && a.getUpdatedAt() != null) {
                timeline.add(TimelineEvent.builder()
                        .at(a.getUpdatedAt().toString())
                        .type("OFFER")
                        .title("Offer from " + company)
                        .detail(lpa == null ? null : lpa + " LPA")
                        .build());
            }
            if (st == ApplicationStatus.REJECTED && a.getUpdatedAt() != null) {
                timeline.add(TimelineEvent.builder()
                        .at(a.getUpdatedAt().toString())
                        .type("REJECTED")
                        .title("Not selected by " + company)
                        .detail(d == null ? null : d.getRole())
                        .build());
            }
        }

        if (cg != null && cg.getUpdatedAt() != null) {
            timeline.add(TimelineEvent.builder()
                    .at(cg.getUpdatedAt().toString())
                    .type("CGPA")
                    .title("CGPA updated")
                    .detail(cg.getCgpa() == null ? null : cg.getCgpa().toPlainString())
                    .build());
        }
        timeline.sort(Comparator.comparing((TimelineEvent e) -> LocalDateTime.parse(e.getAt())).reversed());

        // Open drives this student is assigned to and has not applied to yet
        List<UpcomingDrive> upcoming = new ArrayList<>();
        long eligibleOpen = 0;
        String branch = s.getBranchCode() == null ? "" : s.getBranchCode().trim().toUpperCase(Locale.ROOT);
        Set<Long> seen = new HashSet<>();
        LocalDate today = LocalDate.now();
        for (EligibleDrive ed : eligibleDriveRepository.findEligibleDrivesForStudent(regdno, branch)) {
            Drive d = ed.getDrive();
            if (d == null || !seen.add(d.getId())) continue;
            if (d.getLastDate() != null && d.getLastDate().isBefore(today)) continue;
            eligibleOpen++;
            if (appliedDriveIds.contains(d.getId())) continue;
            upcoming.add(UpcomingDrive.builder()
                    .driveId(d.getId())
                    .company(d.getCompanyName())
                    .role(d.getRole())
                    .lpa(d.getLpaPackage() == null ? null : d.getLpaPackage().doubleValue())
                    .lastDate(d.getLastDate() == null ? null : d.getLastDate().toString())
                    .build());
        }

        return Profile.builder()
                .regdno(s.getRegdno())
                .name(s.getName())
                .gender(s.getGender())
                .email(s.getEmail())
                .phone(s.getPhno())
                .course(s.getCourse())
                .branch(s.getBranchCode())
                .admissionYear(s.getAdmissionYear())
                .passoutYear(s.getDegreeYop())
                .currentYear(s.getCurrentYear())
                .studentStatus(s.getStatus())
                .collegeName(s.getCollegeName())
                .cgpa(cg == null || cg.getCgpa() == null ? null : cg.getCgpa().doubleValue())
                .cgpaUpdatedAt(cg == null || cg.getUpdatedAt() == null ? null : cg.getUpdatedAt().toString())
                .tenthPercentage(career == null ? null : mark(career.getTenthPercentage()))
                .twelfthPercentage(career == null ? null : mark(career.getTwelvthPercentage()))
                .diplomaPercentage(career == null ? null : mark(career.getDiplomaPercentage()))
                .graduationPercentage(career == null ? null : mark(career.getGraduationPercentage()))
                .placementStatus(TpoStudentQueryService.statusOf(total, active, offers))
                .totalApplications(total)
                .offers(offers)
                .eligibleDrives(eligibleOpen)
                .applications(appItems)
                .upcomingDrives(upcoming)
                .timeline(timeline)
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Bulk: assign students to an open drive (additive - never removes anyone)
    // ══════════════════════════════════════════════════════════════════════════

    @Transactional
    public AssignResult assignToDrive(AssignRequest req) {
        if (req.getDriveId() == null) throw new IllegalArgumentException("Choose a drive");
        if (req.getRegdnos() == null || req.getRegdnos().isEmpty()) {
            throw new IllegalArgumentException("Select at least one student");
        }

        Set<String> ids = new LinkedHashSet<>();
        for (String r : req.getRegdnos()) {
            if (r != null && !r.isBlank()) ids.add(r.trim());
        }
        if (ids.size() > MAX_ASSIGN_BATCH) {
            throw new IllegalArgumentException("Select at most " + MAX_ASSIGN_BATCH + " students at a time");
        }

        Drive drive = adminDriveRepository.findById(req.getDriveId())
                .orElseThrow(() -> new IllegalArgumentException("Drive not found: " + req.getDriveId()));

        if (drive.getStatus() != DriveStatus.OPEN) {
            throw new IllegalStateException("Students can only be added to an OPEN drive. "
                    + "Draft drives get their students when they are published.");
        }
        if (drive.getLastDate() != null && drive.getLastDate().isBefore(LocalDate.now())) {
            throw new IllegalStateException("This drive's deadline has passed");
        }

        List<DriveEligibility> rules = driveEligibilityRepository.findByDriveId(drive.getId());

        Map<String, Student> students = new HashMap<>();
        for (Student s : studentRepository.findAllById(ids)) students.put(s.getRegdno(), s);

        Map<String, BigDecimal> cgpaByRegdno = new HashMap<>();
        for (StudentCgpa c : studentCgpaRepository.findByRegdnoIn(new ArrayList<>(ids))) {
            cgpaByRegdno.put(c.getRegdno(), c.getCgpa());
        }

        BigDecimal minCgpa = drive.getMinimumCgpa();

        List<EligibleDrive> toInsert = new ArrayList<>();
        List<AssignSkip> skipped = new ArrayList<>();

        for (String regdno : ids) {
            Student s = students.get(regdno);
            if (s == null) {
                skipped.add(skip(regdno, "Student not found"));
                continue;
            }
            if (eligibleDriveRepository.existsByRegdnoAndDriveId(regdno, drive.getId())) {
                skipped.add(skip(regdno, "Already assigned to this drive"));
                continue;
            }
            if (minCgpa != null && minCgpa.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal cg = cgpaByRegdno.get(regdno);
                if (cg == null) {
                    skipped.add(skip(regdno, "CGPA not available - refresh CGPA first"));
                    continue;
                }
                if (cg.compareTo(minCgpa) < 0) {
                    skipped.add(skip(regdno, "CGPA " + cg.toPlainString() + " is below the required "
                            + minCgpa.toPlainString()));
                    continue;
                }
            }
            if (!rules.isEmpty() && !matchesAnyRule(s, rules, drive)) {
                skipped.add(skip(regdno, "Branch, course or batch is not eligible for this drive"));
                continue;
            }

            toInsert.add(EligibleDrive.builder()
                    .regdno(regdno)
                    .drive(drive)
                    .branchCode(s.getBranchCode() == null ? "" : s.getBranchCode().trim().toUpperCase(Locale.ROOT))
                    .build());
        }

        if (!toInsert.isEmpty()) eligibleDriveRepository.saveAll(toInsert);

        log.info("Assigned {} of {} students to drive {} ({})",
                toInsert.size(), ids.size(), drive.getId(), drive.getCompanyName());

        return AssignResult.builder()
                .driveId(drive.getId())
                .company(drive.getCompanyName())
                .requested(ids.size())
                .assigned(toInsert.size())
                .skipped(skipped)
                .build();
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private boolean matchesAnyRule(Student s, List<DriveEligibility> rules, Drive drive) {
        String branch = s.getBranchCode() == null ? "" : s.getBranchCode().trim().toUpperCase(Locale.ROOT);
        for (DriveEligibility r : rules) {
            if (r.getBranchCode() == null
                    || !r.getBranchCode().trim().toUpperCase(Locale.ROOT).equals(branch)) {
                continue;
            }
            String course = r.getCourse() != null ? r.getCourse() : drive.getEligibleCourse();
            if (course != null && !normCourse(course).equals(normCourse(s.getCourse()))) continue;

            Long yop = r.getPassoutYear() != null ? r.getPassoutYear() : drive.getPassoutYear();
            if (yop != null && !yop.equals(s.getDegreeYop())) continue;

            return true;
        }
        return false;
    }

    private static String normCourse(String c) {
        if (c == null) return "";
        String v = c.trim().toLowerCase(Locale.ROOT);
        while (v.endsWith(".")) v = v.substring(0, v.length() - 1);
        return v.trim();
    }

    private static AssignSkip skip(String regdno, String reason) {
        return AssignSkip.builder().regdno(regdno).reason(reason).build();
    }

    private static Double mark(BigDecimal v) {
        return v == null || v.compareTo(BigDecimal.ZERO) <= 0 ? null : v.doubleValue();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
