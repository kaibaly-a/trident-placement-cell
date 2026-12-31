package com.trident.placement.service;

import com.trident.placement.dto.DriveJDResponse;
import com.trident.placement.dto.admin.AdminDriveResponse;
import com.trident.placement.dto.admin.DriveCreateRequest;
import com.trident.placement.dto.admin.DriveUpdateRequest;
import com.trident.placement.dto.admin.EligibleStudentPreviewDTO;
import com.trident.placement.dto.admin.PublishDriveRequest;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.DriveEligibility;
import com.trident.placement.entity.DriveJD;
import com.trident.placement.entity.DriveJDSelectionStep;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentCareer;
import com.trident.placement.enums.DriveStatus;
import com.trident.placement.enums.DriveType;
import com.trident.placement.repository.AdminApplicationRepository;
import com.trident.placement.repository.AdminDriveRepository;
import com.trident.placement.repository.DriveEligibilityRepository;
import com.trident.placement.repository.DriveJDRepository;
import com.trident.placement.repository.EligibleDriveRepository;
import com.trident.placement.util.BranchCodeUtils;
import com.trident.placement.service.eligibility.EligibilityMatcher;
import com.trident.placement.service.eligibility.EligibilityRules;
import com.trident.placement.service.eligibility.ProgramCatalog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AdminDriveServiceImpl implements AdminDriveService {

    private final AdminDriveRepository adminDriveRepository;
    private final AdminApplicationRepository adminApplicationRepository;
    private final EligibleDriveRepository eligibleDriveRepository;
    private final DriveJDRepository driveJDRepository;
    private final DriveEligibilityRepository driveEligibilityRepository;
    private final com.trident.placement.repository.StudentRepository studentRepository;
    private final com.trident.placement.repository.StudentCareerRepository studentCareerRepository;

    // Injected to trigger eligibility AFTER drive creation
    private final CgpaEligibilityService cgpaEligibilityService;
    private final EligibilityMatcher eligibilityMatcher;
    private final com.trident.placement.service.student.StudentNotificationService notifications;

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    // ── Read ──────────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<AdminDriveResponse> getAllDrivesWithCounts() {
        return getDrivesWithCounts("ALL");
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdminDriveResponse> getDrivesWithCounts(String status) {
        return getDrivesWithCounts(status, null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdminDriveResponse> getDrivesWithCounts(String status, Long passoutYear) {
        String s = status == null ? "ALL" : status.trim().toUpperCase();
        java.time.LocalDate today = java.time.LocalDate.now();
        List<Drive> drives;
        switch (s) {
            case "ACTIVE" -> {
                drives = new java.util.ArrayList<>(adminDriveRepository.findActiveWithBranches(today));
                // Soonest deadline first: what needs attention now.
                drives.sort(java.util.Comparator.comparing(Drive::getLastDate).thenComparing(Drive::getId));
            }
            case "CLOSED" -> {
                drives = new java.util.ArrayList<>(adminDriveRepository.findClosedWithBranches(today));
                drives.sort(java.util.Comparator.comparing(Drive::getLastDate).reversed().thenComparing(Drive::getId));
            }
            case "ALL" -> {
                drives = new java.util.ArrayList<>(adminDriveRepository.findAllWithBranches());
                drives.sort(java.util.Comparator.comparing(Drive::getLastDate).reversed().thenComparing(Drive::getId));
            }
            default -> throw new IllegalArgumentException("status must be ACTIVE, CLOSED or ALL");
        }
        if (passoutYear != null) {
            java.util.Set<Long> ofBatch = adminDriveRepository.findIdsForBatch(passoutYear).stream()
                    .map(Number::longValue).collect(Collectors.toSet());
            drives.removeIf(d -> !ofBatch.contains(d.getId()));
        }
        List<Object[]> countRows = adminDriveRepository.findAllDrivesWithCounts();

        Map<Long, long[]> countsMap = new HashMap<>();
        for (Object[] row : countRows) {
            Long driveId = ((Number) row[0]).longValue();
            long total = row[1] != null ? ((Number) row[1]).longValue() : 0L;
            long shortlisted = row[2] != null ? ((Number) row[2]).longValue() : 0L;
            long approved = row[3] != null ? ((Number) row[3]).longValue() : 0L;
            countsMap.put(driveId, new long[] { total, shortlisted, approved });
        }

        return drives.stream()
                .map(drive -> {
                    long[] counts = countsMap.getOrDefault(
                            drive.getId(), new long[] { 0, 0, 0 });
                    return toDTO(drive, counts[0], counts[1], counts[2]);
                })
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public AdminDriveResponse getDriveById(Long id) {
        Drive drive = findDriveOrThrow(id);
        long[] counts = getCounts(id);
        return toDTO(drive, counts[0], counts[1], counts[2]);
    }

    // ── Create (unified: Drive + JD in one transaction) ───────────────────────

    @Override
    @Transactional
    public AdminDriveResponse createDrive(DriveCreateRequest request) {
        DriveType driveType = parseDriveType(request.getDriveType());

        // New format: institution -> level -> branch. The flat lists are derived from it for the JD.
        List<ProgramCatalog.Choice> choices = null;
        if (request.getEligiblePrograms() != null && !request.getEligiblePrograms().isEmpty()) {
            choices = ProgramCatalog.expand(request.getEligiblePrograms());
            request.setEligibleBranches(choices.stream().map(ProgramCatalog.Choice::branch).distinct().toList());
            request.setAllowedCourses(choices.stream().map(ProgramCatalog.Choice::course).distinct().toList());
        } else if (request.getAllowedCourses() == null || request.getAllowedCourses().isEmpty()) {
            throw new IllegalArgumentException("Select at least one eligible program or branch");
        }
        if (request.getPassoutYear() == null) {
            throw new IllegalArgumentException("Passout year is required");
        }

        // Normalize and validate branch list
        List<String> branchList = Objects.requireNonNullElse(
                BranchCodeUtils.normalizeList(request.getEligibleBranches()), List.of());
        if (branchList.isEmpty()) {
            throw new IllegalArgumentException(
                    "At least one valid branch code is required (e.g. CSE, ETC).");
        }

        // ── 1. Save the core Drive (without branches — stored in DRIVE_ELIGIBILITY) ──
        Drive drive = Drive.builder()
                .companyName(request.getCompanyName().trim())
                .role(request.getRole().trim())
                .driveType(driveType)
                .lpaPackage(request.getLpaPackage())
                .minimumCgpa(request.getMinimumCgpa())
                .lastDate(request.getLastDate())
                .driveDate(request.getDriveDate())
                .description(request.getDescription() != null
                        ? request.getDescription().trim()
                        : null)
                .status(DriveStatus.DRAFT)          // ← DRAFT: not visible to students yet
                .eligibleCourse(request.getAllowedCourses() != null && !request.getAllowedCourses().isEmpty() 
                        ? request.getAllowedCourses().get(0) 
                        : "B.Tech")  // Default to first course or B.Tech
                .passoutYear(request.getPassoutYear())
                // Career marks criteria — null means no minimum required
                .minTenthPercent(request.getMinTenthPercent())
                .minTwelfthPercent(request.getMinTwelfthPercent())
                .minDiplomaPercent(request.getMinDiplomaPercent())
                .minGraduationPercent(request.getMinGraduationPercent())
                .build();

        Drive saved = adminDriveRepository.save(drive);
        log.info("Admin created drive: {} (id={}) branches={} courses={}", saved.getCompanyName(), saved.getId(), branchList, request.getAllowedCourses());

        // ── 2. Save DRIVE_ELIGIBILITY rows for each BRANCH × COURSE combination ──
        List<String> courseList = Objects.requireNonNullElse(request.getAllowedCourses(), List.of("B.Tech"));
        Long passoutYear = request.getPassoutYear();
        
        List<DriveEligibility> eligRows = new ArrayList<>();
        if (choices != null) {
            eligRows.addAll(toRows(choices, saved, passoutYear));
        } else {
            for (String branch : branchList) {
                for (String course : courseList) {
                    eligRows.add(DriveEligibility.builder()
                            .drive(saved)
                            .branchCode(branch)
                            .course(course)
                            .passoutYear(passoutYear)
                            .build());
                }
            }
        }
        driveEligibilityRepository.saveAll(eligRows);
        log.info("Saved {} DRIVE_ELIGIBILITY rows for drive id={} (branches={}, courses={})", 
                eligRows.size(), saved.getId(), branchList.size(), courseList.size());

        // ── 3. Save the Job Description (if any JD fields are present) ────────
        buildAndSaveJd(saved, request);

        // ── 4. Async eligibility assignment (branch + CGPA filtered) ─────────
        cgpaEligibilityService.scheduleAssignEligibleStudentsAfterCommit(saved.getId());

        AdminDriveResponse created = toDTO(saved, 0L, 0L, 0L);
        created.setBranches(eligRows.stream().map(DriveEligibility::getBranchCode).distinct().toList());
        created.setEligiblePrograms(ProgramCatalog.describe(eligRows, saved.getEligibleCourse()));
        return created;
    }

    // ── Update ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public AdminDriveResponse updateDrive(Long id, DriveUpdateRequest request) {
        Drive drive = findDriveOrThrow(id);

        // A published drive has students and results to protect; DriveEditService does that.
        if (drive.getStatus() != DriveStatus.DRAFT) {
            throw new IllegalStateException("This drive is already published. Use PUT /drives/{id}/edit to change it.");
        }

        boolean programsSent = request.getEligiblePrograms() != null && !request.getEligiblePrograms().isEmpty();
        if ((request.getBranches() != null || request.getEligibleCourse() != null)
                && (programsSent || driveEligibilityRepository.findByDriveId(id).stream().anyMatch(r -> r.getInstitution() != null))) {
            throw new IllegalArgumentException(
                    "This drive's eligibility is set per institution. Send eligiblePrograms instead of branches or eligibleCourse.");
        }

        boolean cgpaChanged = request.getMinimumCgpa() != null
                && !request.getMinimumCgpa().equals(drive.getMinimumCgpa());

        // ── Update drive fields FIRST ──────────────────────────────────────
        if (request.getCompanyName() != null)
            drive.setCompanyName(request.getCompanyName().trim());
        if (request.getRole() != null)
            drive.setRole(request.getRole().trim());
        if (request.getDriveType() != null)
            drive.setDriveType(parseDriveType(request.getDriveType()));
        if (request.getLpaPackage() != null)
            drive.setLpaPackage(request.getLpaPackage());
        if (request.getMinimumCgpa() != null)
            drive.setMinimumCgpa(request.getMinimumCgpa());
        if (request.getLastDate() != null)
            drive.setLastDate(request.getLastDate());
        if (request.getDescription() != null)
            drive.setDescription(request.getDescription().trim());
        if (request.getEligibleCourse() != null)
            drive.setEligibleCourse(request.getEligibleCourse());
        if (request.getPassoutYear() != null)
            drive.setPassoutYear(request.getPassoutYear());
        // Career marks — only update if explicitly provided
        if (request.getMinTenthPercent() != null)
            drive.setMinTenthPercent(request.getMinTenthPercent());
        if (request.getMinTwelfthPercent() != null)
            drive.setMinTwelfthPercent(request.getMinTwelfthPercent());
        if (request.getMinDiplomaPercent() != null)
            drive.setMinDiplomaPercent(request.getMinDiplomaPercent());
        if (request.getMinGraduationPercent() != null)
            drive.setMinGraduationPercent(request.getMinGraduationPercent());

        // ── Then handle branches (which uses the updated course/passoutYear) ──
        boolean branchesChanged = false;
        if (programsSent) {
            List<ProgramCatalog.Choice> choices = ProgramCatalog.expand(request.getEligiblePrograms());
            driveEligibilityRepository.deleteByDriveId(id);
            driveEligibilityRepository.saveAll(toRows(choices, drive, drive.getPassoutYear()));
            drive.setEligibleCourse(choices.get(0).course());
            branchesChanged = true;
        }
        if (request.getBranches() != null) {
            List<String> normalized = BranchCodeUtils.normalizeList(request.getBranches());
            // Compare existing branch codes with requested ones
            List<String> existingBranches = driveEligibilityRepository.findByDriveId(id)
                    .stream().map(DriveEligibility::getBranchCode).collect(Collectors.toList());
            branchesChanged = !BranchCodeUtils.sameBranchSet(existingBranches, normalized);

            if (branchesChanged && !normalized.isEmpty()) {
                // Replace all DRIVE_ELIGIBILITY rows for this drive
                driveEligibilityRepository.deleteByDriveId(id);
                List<DriveEligibility> newRows = normalized.stream()
                        .map(branch -> DriveEligibility.builder()
                                .drive(drive)
                                .branchCode(branch)
                                .course(drive.getEligibleCourse())
                                .passoutYear(drive.getPassoutYear())
                                .build())
                        .collect(Collectors.toList());
                driveEligibilityRepository.saveAll(newRows);
                log.info("Updated DRIVE_ELIGIBILITY rows for drive id={}: {}", id, normalized);
            }
        }

        Drive updated = adminDriveRepository.save(drive);
        log.info("Admin updated drive: {} (id={})", updated.getCompanyName(), updated.getId());

        // If eligible course or passout year changed, update all DRIVE_ELIGIBILITY rows
        if ((request.getEligibleCourse() != null || request.getPassoutYear() != null) && !branchesChanged) {
            List<DriveEligibility> existingRows = driveEligibilityRepository.findByDriveId(id);
            existingRows.forEach(row -> {
                if (request.getEligibleCourse() != null)
                    row.setCourse(request.getEligibleCourse());
                if (request.getPassoutYear() != null)
                    row.setPassoutYear(request.getPassoutYear());
            });
            driveEligibilityRepository.saveAll(existingRows);
            log.info("Updated DRIVE_ELIGIBILITY course/passoutYear for drive id={}", id);
        }

        // If minimumCgpa or branches changed → re-run eligibility for this drive
        if (cgpaChanged || branchesChanged) {
            log.info("Eligibility criteria changed for drive {} — re-running eligibility", id);
            eligibleDriveRepository.deleteByDriveId(id);
            cgpaEligibilityService.scheduleAssignEligibleStudentsAfterCommit(id);
        }

        long[] counts = getCounts(id);
        return toDTO(updated, counts[0], counts[1], counts[2]);
    }

    // ── Delete ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public void deleteDrive(Long id) {
        Drive drive = findDriveOrThrow(id);

        long totalApplicants = getCounts(id)[0];

        if (totalApplicants > 0) {
            throw new IllegalStateException(
                    "Cannot delete drive '" + drive.getCompanyName() +
                            "' — it has " + totalApplicants + " application(s). " +
                            "Close the drive instead.");
        }

        // Everything that points to the drive goes first. Its notifications and change history are
        // deleted by the database (ON DELETE CASCADE).
        eligibleDriveRepository.deleteByDriveId(id);
        driveJDRepository.deleteStepsByDriveId(id);
        driveJDRepository.deleteByDriveId(id);
        adminDriveRepository.deleteOldBranches(id);
        try {
            adminDriveRepository.deleteById(id);
            adminDriveRepository.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            log.warn("Drive {} could not be deleted", id, e);
            throw new IllegalStateException("This drive is in use, for example because a student has just applied. "
                    + "Reload the page, and close the drive instead of deleting it.");
        }
        log.info("Admin deleted drive id={}", id);
    }

    // ── Toggle Status ─────────────────────────────────────────────────────────

    @Override
    @Transactional
    public AdminDriveResponse toggleDriveStatus(Long id) {
        Drive drive = findDriveOrThrow(id);

        DriveStatus newStatus = drive.getStatus() == DriveStatus.OPEN
                ? DriveStatus.CLOSED
                : DriveStatus.OPEN;

        drive.setStatus(newStatus);
        Drive updated = adminDriveRepository.save(drive);
        log.info("Admin toggled drive id={} status to {}", id, newStatus);

        long[] counts = getCounts(id);
        return toDTO(updated, counts[0], counts[1], counts[2]);
    }

    // ── Review & Publish flow ─────────────────────────────────────────────────

    /**
     * GET /api/admin/drives/{id}/eligible-students
     *
     * Returns all students who are eligible for this drive based on:
     *   1. Branch match (DRIVE_ELIGIBILITY rows)
     *   2. Career marks criteria (min 10th / 12th / diploma / graduation %)
     *
     * Called after admin hits "Next" on the create form.
     * Admin reviews the list, selects/deselects students, then hits "Publish".
     */
    @Override
    @Transactional(readOnly = true)
    public List<EligibleStudentPreviewDTO> getEligibleStudentPreviews(Long driveId) {
        Drive drive = findDriveOrThrow(driveId);

        List<EligibleStudentPreviewDTO> result = eligibilityMatcher.findMatching(drive).stream()
                .map(m -> {
                    Student s = m.student();
                    StudentCareer c = m.career();
                    return EligibleStudentPreviewDTO.builder()
                            .regdno(s.getRegdno())
                            .name(s.getName())
                            .institution(EligibilityRules.institutionOf(s).map(Enum::name).orElse(null))
                            .branchCode(s.getBranchCode())
                            .course(s.getCourse())
                            .degreeYop(s.getDegreeYop())
                            .tenthPercentage(c == null ? null : toDouble(c.getTenthPercentage()))
                            .twelfthPercentage(c == null ? null : toDouble(c.getTwelvthPercentage()))
                            .diplomaPercentage(c == null ? null : toDouble(c.getDiplomaPercentage()))
                            .graduationPercentage(c == null ? null : toDouble(c.getGraduationPercentage()))
                            .build();
                })
                .collect(Collectors.toList());

        log.info("Drive {} eligible student preview: {} students", driveId, result.size());
        return result;
    }

    /**
     * PATCH /api/admin/drives/{id}/publish
     *
     * Transitions a DRAFT drive to OPEN status.
     * Only the regdnos in request.selectedRegdnos will see this drive
     * (stored in ELIGIBLE_DRIVES with their branchCode).
     *
     * If selectedRegdnos is null/empty, falls back to ALL eligible students.
     */
    @Override
    @Transactional
    public AdminDriveResponse publishDrive(Long driveId, PublishDriveRequest request) {
        Drive drive = findDriveOrThrow(driveId);

        if (drive.getStatus() != com.trident.placement.enums.DriveStatus.DRAFT) {
            throw new IllegalStateException(
                    "Drive '" + drive.getCompanyName() + "' is not in DRAFT status. " +
                    "Only DRAFT drives can be published.");
        }

        // Only students who satisfy the drive's eligibility rule can be published to.
        Map<String, Student> eligible = new java.util.LinkedHashMap<>();
        eligibilityMatcher.findMatching(drive).forEach(m -> eligible.put(m.student().getRegdno(), m.student()));

        List<String> selectedRegdnos = request.getSelectedRegdnos();

        // If admin didn't explicitly select anyone, include ALL eligible students
        if (selectedRegdnos == null || selectedRegdnos.isEmpty()) {
            log.info("No students explicitly selected for drive {} — including all eligible students", driveId);
            selectedRegdnos = new ArrayList<>(eligible.keySet());
        }
        List<String> notEligible = selectedRegdnos.stream().filter(r -> !eligible.containsKey(r)).toList();
        if (!notEligible.isEmpty()) {
            throw new IllegalArgumentException(notEligible.size() + " selected student(s) are not eligible for this drive, e.g. "
                    + notEligible.get(0) + ". Reload the list and select again.");
        }

        // Clear any existing eligible_drives rows (safety — shouldn't exist for DRAFT)
        eligibleDriveRepository.deleteByDriveId(driveId);

        // Insert ELIGIBLE_DRIVES rows only for selected students
        List<com.trident.placement.entity.EligibleDrive> toInsert = new ArrayList<>();
        for (String regdno : new java.util.LinkedHashSet<>(selectedRegdnos)) {
            String branch = eligible.get(regdno).getBranchCode();
            toInsert.add(com.trident.placement.entity.EligibleDrive.builder()
                    .regdno(regdno)
                    .drive(drive)
                    .branchCode(branch == null ? "" : branch.trim().toUpperCase())
                    .build());
        }

        if (!toInsert.isEmpty()) {
            eligibleDriveRepository.saveAll(toInsert);
        }

        // Flip status to OPEN — now visible to selected students
        drive.setStatus(com.trident.placement.enums.DriveStatus.OPEN);
        Drive published = adminDriveRepository.save(drive);
        notifications.driveAvailable(driveId, toInsert.stream().map(e -> e.getRegdno()).toList());

        log.info("Drive {} '{}' published to {} students",
                driveId, published.getCompanyName(), toInsert.size());

        long[] counts = getCounts(driveId);
        return toDTO(published, counts[0], counts[1], counts[2]);
    }

    private static Double toDouble(java.math.BigDecimal v) {
        return v == null ? null : v.doubleValue();
    }

    /** One DRIVE_ELIGIBILITY row per institution + course + branch. */
    private List<DriveEligibility> toRows(List<ProgramCatalog.Choice> choices, Drive drive, Long passoutYear) {
        return choices.stream()
                .map(c -> DriveEligibility.builder()
                        .drive(drive)
                        .institution(c.institution())
                        .course(c.course())
                        .branchCode(c.branch())
                        .passoutYear(passoutYear)
                        .build())
                .collect(Collectors.toList());
    }

    // ── Private Helpers ───────────────────────────────────────────────────────

    /**
     * Builds and saves a DriveJD from the unified create request.
     * If none of the JD-specific fields are present, no JD row is created
     * (admin can add it later via PATCH /api/admin/drives/{id}/jd).
     */
    private void buildAndSaveJd(Drive drive, DriveCreateRequest req) {
        // Only persist JD if at least one JD field is provided
        boolean hasJdContent = req.getAboutCompany() != null
                || req.getRoleOverview() != null
                || req.getJobLocation() != null
                || req.getSelectionProcess() != null;

        if (!hasJdContent) {
            log.debug("No JD fields in create request for drive id={} — skipping JD creation", drive.getId());
            return;
        }

        DriveJD jd = DriveJD.builder()
                .drive(drive)
                .jobLocation(req.getJobLocation())
                .employmentType(req.getEmploymentType())
                .workMode(req.getWorkMode())
                .vacancies(req.getVacancies())
                .serviceAgreement(req.getServiceAgreement())
                .joining(req.getJoining())
                // cgpaCutoffDisplay: prefer explicit display string, fall back to
                // minimumCgpa.toString()
                .cgpaCutoff(req.getCgpaCutoffDisplay() != null
                        ? req.getCgpaCutoffDisplay()
                        : req.getMinimumCgpa().toPlainString())
                .backlogsAllowed(Boolean.TRUE.equals(req.getBacklogsAllowed()) ? true : false)
                .allowedBranches(listToPipe(req.getEligibleBranches()))
                .allowedCourses(listToPipe(req.getAllowedCourses()))
                .batch(req.getBatch())
                .aboutCompany(req.getAboutCompany())
                .website(req.getWebsite())
                .headquarters(req.getHeadquarters())
                .roleOverview(req.getRoleOverview())
                .requiredSkills(listToPipe(req.getRequiredSkills()))
                .keyResponsibilities(listToPipe(req.getKeyResponsibilities()))
                .whyJoin(listToPipe(req.getWhyJoin()))
                .build();

        // Attach selection steps
        if (req.getSelectionProcess() != null) {
            List<DriveJDSelectionStep> steps = req.getSelectionProcess().stream()
                    .filter(s -> s.getDescription() != null && !s.getDescription().isBlank())
                    .map(s -> DriveJDSelectionStep.builder()
                            .driveJD(jd)
                            .description(s.getDescription().trim())
                            .eliminationRound(s.isEliminationRound())
                            .build())
                    .collect(Collectors.toList());
            jd.getSelectionSteps().addAll(steps);
        }

        driveJDRepository.save(jd);
        log.info("JD created inline for drive id={} ({})", drive.getId(), drive.getCompanyName());
    }

    private String listToPipe(List<String> list) {
        if (list == null || list.isEmpty())
            return null;
        return list.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .collect(Collectors.joining("|"));
    }

    private Drive findDriveOrThrow(Long id) {
        return adminDriveRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Drive not found with id: " + id));
    }

    private DriveType parseDriveType(String type) {
        try {
            return DriveType.valueOf(type.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid drive type: '" + type + "'. Valid: ON_CAMPUS, OFF_CAMPUS, POOL");
        }
    }

    private AdminDriveResponse toDTO(Drive drive, long totalApplicants,
            long shortlistedCount, long selectedCount) {
        // Derive branch list from DRIVE_ELIGIBILITY rows
        List<String> branches = drive.getEligibilityRows() == null ? List.of()
                : drive.getEligibilityRows().stream()
                        .map(DriveEligibility::getBranchCode)
                        .distinct()
                        .collect(Collectors.toList());

        return AdminDriveResponse.builder()
                .id(drive.getId())
                .companyName(drive.getCompanyName())
                .role(drive.getRole())
                .driveType(drive.getDriveType().name())
                .lpaPackage(drive.getLpaPackage())
                .minimumCgpa(drive.getMinimumCgpa())
                .lastDate(drive.getLastDate().format(DATE_FMT))
                .driveDate(drive.getDriveDate() == null ? null : drive.getDriveDate().format(DATE_FMT))
                .description(drive.getDescription())
                .status(drive.getStatus().name())
                .totalApplicants(totalApplicants)
                .shortlistedCount(shortlistedCount)
                .selectedCount(selectedCount)
                .createdAt(drive.getCreatedAt())
                .updatedAt(drive.getUpdatedAt())
                .branches(branches)
                .eligiblePrograms(ProgramCatalog.describe(drive.getEligibilityRows(), drive.getEligibleCourse()))
                .eligibleCourse(drive.getEligibleCourse())
                .passoutYear(drive.getPassoutYear())
                .minTenthPercent(drive.getMinTenthPercent())
                .minTwelfthPercent(drive.getMinTwelfthPercent())
                .minDiplomaPercent(drive.getMinDiplomaPercent())
                .minGraduationPercent(drive.getMinGraduationPercent())
                .build();
    }

    private long[] getCounts(Long driveId) {
        List<Object[]> results = adminDriveRepository.findApplicationCountsByDriveId(driveId);
        if (results == null || results.isEmpty() || results.get(0) == null) {
            return new long[] { 0L, 0L, 0L };
        }
        Object[] raw = results.get(0);
        long total = raw[0] != null ? ((Number) raw[0]).longValue() : 0L;
        long shortlisted = raw[1] != null ? ((Number) raw[1]).longValue() : 0L;
        long approved = raw[2] != null ? ((Number) raw[2]).longValue() : 0L;
        return new long[] { total, shortlisted, approved };
    }
}