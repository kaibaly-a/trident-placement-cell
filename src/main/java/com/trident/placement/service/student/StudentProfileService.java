package com.trident.placement.service.student;

import com.trident.placement.dto.student.StudentProfileDtos.Academic;
import com.trident.placement.dto.student.StudentProfileDtos.CgpaRefreshResult;
import com.trident.placement.dto.student.StudentProfileDtos.DocumentView;
import com.trident.placement.dto.student.StudentProfileDtos.Limits;
import com.trident.placement.dto.student.StudentProfileDtos.ProfileUpdateRequest;
import com.trident.placement.dto.student.StudentProfileDtos.ProfileView;
import com.trident.placement.dto.student.StudentProfileDtos.SkillRequest;
import com.trident.placement.dto.student.StudentProfileDtos.SkillView;
import com.trident.placement.entity.PlacementStudentDocument;
import com.trident.placement.entity.PlacementStudentDocument.Type;
import com.trident.placement.entity.PlacementStudentProfile;
import com.trident.placement.entity.PlacementStudentSkill;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentCareer;
import com.trident.placement.entity.StudentCgpa;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.PlacementStudentProfileRepository;
import com.trident.placement.repository.PlacementStudentSkillRepository;
import com.trident.placement.repository.StudentCareerRepository;
import com.trident.placement.repository.StudentCgpaRepository;
import com.trident.placement.service.CgpaEligibilityService;
import com.trident.placement.service.bput.BputException;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The signed-in student's profile. Academic data is read from the college / BPUT sources and is
 * never writable here; students maintain only professional links, location, preferred role,
 * skills and documents.
 */
@Slf4j
@Service
public class StudentProfileService {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final PlacementStudentProfileRepository profiles;
    private final PlacementStudentSkillRepository skills;
    private final StudentCareerRepository careers;
    private final StudentCgpaRepository cgpas;
    private final CgpaEligibilityService cgpaService;
    private final StudentDocumentService documentService;

    private final int maxSkills;
    private final Duration refreshCooldown;
    private final Duration refreshTimeout;

    /** Last CGPA refresh per student (in memory, per server instance). */
    private final Map<String, Instant> lastRefresh = new ConcurrentHashMap<>();
    /** Small dedicated pool so a slow BPUT service cannot tie up request threads indefinitely. */
    private final ExecutorService bputPool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "student-cgpa-refresh");
        t.setDaemon(true);
        return t;
    });

    public StudentProfileService(PlacementStudentProfileRepository profiles,
                                 PlacementStudentSkillRepository skills,
                                 StudentCareerRepository careers,
                                 StudentCgpaRepository cgpas,
                                 CgpaEligibilityService cgpaService,
                                 StudentDocumentService documentService,
                                 @Value("${app.profile.max-skills:30}") int maxSkills,
                                 @Value("${app.profile.cgpa-refresh-cooldown:PT5M}") Duration refreshCooldown,
                                 @Value("${app.profile.cgpa-refresh-timeout:PT45S}") Duration refreshTimeout) {
        this.profiles = profiles;
        this.skills = skills;
        this.careers = careers;
        this.cgpas = cgpas;
        this.cgpaService = cgpaService;
        this.documentService = documentService;
        this.maxSkills = maxSkills;
        this.refreshCooldown = refreshCooldown;
        this.refreshTimeout = refreshTimeout;
    }

    @PreDestroy
    void shutdown() {
        bputPool.shutdownNow();
    }

    // ── profile ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public ProfileView view(Student s) {
        String regdno = s.getRegdno();
        PlacementStudentProfile p = profiles.findById(regdno).orElse(null);
        StudentCareer career = careers.findByRegdno(regdno).orElse(null);
        StudentCgpa cgpa = cgpas.findByRegdno(regdno).orElse(null);
        List<PlacementStudentSkill> skillRows = skills.findByRegdnoOrderByCategoryAscNameAsc(regdno);
        List<PlacementStudentDocument> docs = documentService.list(regdno);

        Double cgpaValue = cgpa == null || cgpa.getCgpa() == null || cgpa.getCgpa().signum() <= 0
                ? null : cgpa.getCgpa().doubleValue();
        Double tenth = positive(career == null ? null : career.getTenthPercentage());
        Double twelfth = positive(career == null ? null : career.getTwelvthPercentage());

        Academic academic = Academic.builder()
                .degree(blankToNull(s.getCourse()))
                .branch(blankToNull(s.getBranchCode()))
                .admissionYear(blankToNull(s.getAdmissionYear()))
                .graduationYear(positiveLong(s.getDegreeYop()))
                .currentYear(positiveLong(s.getCurrentYear()))
                .cgpa(cgpaValue)
                .cgpaUpdatedAt(cgpaValue == null || cgpa.getUpdatedAt() == null ? null : cgpa.getUpdatedAt().format(ISO))
                .tenthPercentage(tenth)
                .tenthYear(career == null ? null : positiveLong(career.getTenthYop()))
                .twelfthPercentage(twelfth)
                .twelfthYear(career == null ? null : positiveLong(career.getTwelvthYop()))
                .diplomaPercentage(positive(career == null ? null : career.getDiplomaPercentage()))
                .diplomaYear(career == null ? null : positiveLong(career.getDiplomaYop()))
                // No board or backlog source exists in the database yet: reported as unavailable.
                .tenthBoard(null).twelfthBoard(null).totalBacklogs(null).activeBacklogs(null)
                .build();

        List<SkillView> skillViews = skillRows.stream()
                .map(k -> SkillView.builder().id(k.getId()).name(k.getName()).category(k.getCategory()).build())
                .toList();

        Long photoId = null;
        boolean hasResume = false;
        List<DocumentView> docViews = new java.util.ArrayList<>();
        for (PlacementStudentDocument d : docs) {
            if (Type.PROFILE_PHOTO.name().equals(d.getDocumentType())) {
                photoId = d.getId();
                continue; // the photo is shown in the header, not in the document list
            }
            if (Type.RESUME.name().equals(d.getDocumentType())) hasResume = true;
            docViews.add(DocumentView.builder()
                    .id(d.getId())
                    .type(d.getDocumentType())
                    .title(d.getTitle())
                    .fileName(d.getOriginalFileName())
                    .contentType(d.getContentType())
                    .size(d.getFileSize() == null ? 0 : d.getFileSize())
                    .uploadedAt(d.getUploadedAt() == null ? null : d.getUploadedAt().format(ISO))
                    .canDelete(documentService.canDelete(d.getDocumentType()))
                    .build());
        }

        String location = p == null ? null : p.getCurrentLocation();
        String linkedin = p == null ? null : p.getLinkedinUrl();
        String github = p == null ? null : p.getGithubUrl();
        String portfolio = p == null ? null : p.getPortfolioUrl();

        long technical = skillRows.stream().filter(k -> PlacementStudentSkill.TECHNICAL.equals(k.getCategory())).count();
        long soft = skillRows.size() - technical;

        var completion = ProfileCompletionCalculator.compute(new ProfileCompletionCalculator.Facts(
                photoId != null,
                blankToNull(s.getPhno()) != null,
                location != null,
                cgpaValue != null,
                tenth != null && twelfth != null,
                (int) technical, (int) soft,
                hasResume,
                linkedin != null,
                github != null || portfolio != null));

        return ProfileView.builder()
                .regdno(regdno)
                .name(blankToNull(s.getName()))
                .email(blankToNull(s.getEmail()))
                .phone(blankToNull(s.getPhno()))
                .collegeName(blankToNull(s.getCollegeName()))
                .currentLocation(location)
                .linkedinUrl(linkedin)
                .githubUrl(github)
                .portfolioUrl(portfolio)
                .preferredRole(p == null ? null : p.getPreferredRole())
                .academic(academic)
                .skills(skillViews)
                .documents(docViews)
                .photoDocumentId(photoId)
                .completion(completion)
                .limits(Limits.builder()
                        .maxPdfBytes(documentService.maxPdfBytes())
                        .maxPhotoBytes(documentService.maxPhotoBytes())
                        .maxCertificates(documentService.maxCertificates())
                        .maxSkills(maxSkills)
                        .canDeleteResume(documentService.canDelete(Type.RESUME.name()))
                        .canDeleteCertificates(documentService.canDelete(Type.CERTIFICATE.name()))
                        .canDeletePhoto(documentService.canDelete(Type.PROFILE_PHOTO.name()))
                        .build())
                .build();
    }

    /** Updates only the student-maintained fields. Identity and academic data are not accepted. */
    @Transactional
    public void update(Student s, ProfileUpdateRequest req) {
        if (req == null) throw ApiException.badRequest("Nothing to update.");
        String location = ProfileRules.text(req.getCurrentLocation(), "Current location");
        String role = ProfileRules.text(req.getPreferredRole(), "Preferred role");
        String linkedin = ProfileRules.url(req.getLinkedinUrl(), "LinkedIn", "linkedin.com");
        String github = ProfileRules.url(req.getGithubUrl(), "GitHub", "github.com");
        String portfolio = ProfileRules.url(req.getPortfolioUrl(), "Portfolio", null);

        PlacementStudentProfile p = profiles.findById(s.getRegdno())
                .orElseGet(() -> PlacementStudentProfile.builder().regdno(s.getRegdno()).build());
        p.setCurrentLocation(location);
        p.setPreferredRole(role);
        p.setLinkedinUrl(linkedin);
        p.setGithubUrl(github);
        p.setPortfolioUrl(portfolio);
        profiles.save(p);
    }

    // ── skills ───────────────────────────────────────────────────────────────

    @Transactional
    public void addSkill(Student s, SkillRequest req) {
        String name = ProfileRules.skillName(req == null ? null : req.getName());
        String category = ProfileRules.category(req.getCategory());
        String key = ProfileRules.skillKey(name);
        if (skills.countByRegdno(s.getRegdno()) >= maxSkills) {
            throw ApiException.badRequest("You can add at most " + maxSkills + " skills.");
        }
        if (skills.existsByRegdnoAndSkillKey(s.getRegdno(), key)) {
            throw ApiException.conflict("\"" + name + "\" is already in your skills.");
        }
        try {
            skills.saveAndFlush(PlacementStudentSkill.builder()
                    .regdno(s.getRegdno()).category(category).name(name).skillKey(key).build());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("\"" + name + "\" is already in your skills.");
        }
    }

    @Transactional
    public void updateSkill(Student s, Long id, SkillRequest req) {
        PlacementStudentSkill skill = skills.findByIdAndRegdno(id, s.getRegdno())
                .orElseThrow(() -> ApiException.notFound("Skill not found."));
        String name = ProfileRules.skillName(req == null ? null : req.getName());
        String category = ProfileRules.category(req.getCategory());
        String key = ProfileRules.skillKey(name);
        if (skills.existsByRegdnoAndSkillKeyAndIdNot(s.getRegdno(), key, id)) {
            throw ApiException.conflict("\"" + name + "\" is already in your skills.");
        }
        skill.setName(name);
        skill.setCategory(category);
        skill.setSkillKey(key);
        try {
            skills.saveAndFlush(skill);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("\"" + name + "\" is already in your skills.");
        }
    }

    @Transactional
    public void deleteSkill(Student s, Long id) {
        PlacementStudentSkill skill = skills.findByIdAndRegdno(id, s.getRegdno())
                .orElseThrow(() -> ApiException.notFound("Skill not found."));
        skills.delete(skill);
    }

    // ── CGPA ─────────────────────────────────────────────────────────────────

    /**
     * Fetches the student's CGPA from BPUT now and stores it only when a valid value comes back.
     * On failure or timeout the stored CGPA stays as it was.
     */
    public CgpaRefreshResult refreshCgpa(Student s) {
        String regdno = s.getRegdno();
        Instant now = Instant.now();
        Instant last = lastRefresh.get(regdno);
        if (last != null && last.plus(refreshCooldown).isAfter(now)) {
            long wait = Math.max(1, Duration.between(now, last.plus(refreshCooldown)).toSeconds());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "CGPA was refreshed recently. Try again in " + (wait >= 60 ? (wait + 59) / 60 + " min" : wait + " s") + ".");
        }
        lastRefresh.put(regdno, now);

        BigDecimal cgpa = null;
        String problem = "No result could be fetched from BPUT right now.";
        Future<BigDecimal> f = bputPool.submit(() -> cgpaService.fetchCgpaForStudent(s));
        try {
            cgpa = f.get(refreshTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            log.warn("CGPA refresh timed out for {}", regdno);
            return CgpaRefreshResult.builder().status("TIMEOUT")
                    .message("The BPUT result service did not respond in time. Your saved CGPA was not changed.").build();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CGPA refresh was interrupted.");
        } catch (Exception e) {
            log.warn("CGPA refresh failed for {}: {}", regdno, e.getMessage());
            if (e.getCause() instanceof BputException b) problem = b.getMessage();
        }

        if (cgpa == null || cgpa.signum() <= 0 || cgpa.compareTo(BigDecimal.TEN) > 0) {
            return CgpaRefreshResult.builder().status("NO_RESULT")
                    .message(problem + " Your saved CGPA was not changed.").build();
        }
        cgpaService.storeCgpa(regdno, cgpa);
        log.info("Student {} refreshed CGPA: {}", regdno, cgpa);
        return CgpaRefreshResult.builder().status("UPDATED").message("CGPA updated from BPUT results.").build();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static Double positive(BigDecimal v) {
        return v == null || v.signum() <= 0 ? null : v.doubleValue();
    }

    private static Long positiveLong(Long v) {
        return v == null || v <= 0 ? null : v;
    }

    static String format(LocalDateTime t) {
        return t == null ? null : t.format(ISO);
    }
}
