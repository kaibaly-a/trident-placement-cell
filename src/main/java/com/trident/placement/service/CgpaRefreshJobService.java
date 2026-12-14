package com.trident.placement.service;

import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaFailure;
import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaJob;
import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaRefreshRequest;
import com.trident.placement.entity.Student;
import com.trident.placement.repository.StudentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Scoped, observable CGPA refresh for the TPO portal.
 *
 * Unlike the legacy "refresh all" (every student admitted 3+ years ago, alumni included),
 * a job here ALWAYS has an explicit scope: either the students the TPO selected, or ONE batch
 * (optionally one branch of it). There is intentionally no "everyone" option.
 *
 * It reuses the existing BPUT integration (CgpaEligibilityService.fetchCgpaForStudent /
 * storeCgpa). Only one job runs at a time so BPUT is never hit by parallel bulk jobs.
 *
 * Job history is kept in memory (last {@value #MAX_JOBS_KEPT} jobs) and is lost when the server
 * restarts. The durable per-student "last refreshed" time is student_cgpa.updated_at.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CgpaRefreshJobService {

    private static final int MAX_STUDENTS_PER_JOB = 3000;
    private static final int MAX_JOBS_KEPT = 20;
    private static final int MAX_FAILURES_KEPT = 300;

    private final StudentRepository studentRepository;
    private final CgpaEligibilityService cgpaEligibilityService;

    private static class Job {
        String id;
        String scopeLabel;
        String requestedBy;
        LocalDateTime startedAt;
        LocalDateTime finishedAt;
        boolean running = true;
        List<String> regdnos = new ArrayList<>();
        int processed;
        int success;
        int failed;
        List<CgpaFailure> failures = new ArrayList<>();
    }

    private final Map<String, Job> jobs = new LinkedHashMap<>();

    // ── Create (validates scope; does not start the work) ─────────────────────

    public synchronized CgpaJob createJob(CgpaRefreshRequest req, String requestedBy) {
        for (Job existing : jobs.values()) {
            if (existing.running) {
                throw new IllegalStateException(
                        "A CGPA refresh is already running (" + existing.scopeLabel + "). Wait for it to finish.");
            }
        }

        List<Student> students;
        String label;

        if (req.getRegdnos() != null && !req.getRegdnos().isEmpty()) {
            Set<String> ids = new LinkedHashSet<>();
            for (String r : req.getRegdnos()) {
                if (r != null && !r.isBlank()) ids.add(r.trim());
            }
            students = studentRepository.findAllById(ids);
            label = students.size() + " selected student" + (students.size() == 1 ? "" : "s");
        } else if (req.getPassoutYear() != null) {
            students = new ArrayList<>(studentRepository.findByDegreeYop(req.getPassoutYear()));
            label = "Batch of " + req.getPassoutYear();
            if (req.getBranch() != null && !req.getBranch().isBlank()) {
                String branch = req.getBranch().trim().toUpperCase(Locale.ROOT);
                students.removeIf(s -> s.getBranchCode() == null
                        || !s.getBranchCode().trim().toUpperCase(Locale.ROOT).equals(branch));
                label += " - " + branch;
            }
        } else {
            throw new IllegalArgumentException("Select students or choose a batch to refresh");
        }

        if (students.isEmpty()) {
            throw new IllegalArgumentException("No students found for this selection");
        }
        if (students.size() > MAX_STUDENTS_PER_JOB) {
            throw new IllegalArgumentException("Too many students (" + students.size() + "). "
                    + "Refresh at most " + MAX_STUDENTS_PER_JOB + " at a time - narrow it by branch.");
        }

        Job job = new Job();
        job.id = UUID.randomUUID().toString();
        job.scopeLabel = label;
        job.requestedBy = requestedBy;
        job.startedAt = LocalDateTime.now();
        for (Student s : students) job.regdnos.add(s.getRegdno());

        jobs.put(job.id, job);
        while (jobs.size() > MAX_JOBS_KEPT) {
            String oldest = jobs.keySet().iterator().next();
            jobs.remove(oldest);
        }

        log.info("CGPA refresh job {} created: {} ({} students) by {}", job.id, label, students.size(), requestedBy);
        return snapshot(job);
    }

    // ── Run (background) ──────────────────────────────────────────────────────

    @Async("cgpaTaskExecutor")
    public void runJob(String jobId) {
        Job job;
        synchronized (this) {
            job = jobs.get(jobId);
        }
        if (job == null) return;

        try {
            for (String regdno : job.regdnos) {
                String failure = null;
                try {
                    Optional<Student> opt = studentRepository.findById(regdno);
                    if (opt.isEmpty()) {
                        failure = "Student not found";
                    } else if (opt.get().getDob() == null || opt.get().getDob().isBlank()) {
                        failure = "No date of birth on record";
                    } else {
                        BigDecimal cgpa = cgpaEligibilityService.fetchCgpaForStudent(opt.get());
                        if (cgpa == null) {
                            failure = "BPUT returned no result";
                        } else {
                            cgpaEligibilityService.storeCgpa(regdno, cgpa);
                        }
                    }
                } catch (Exception ex) {
                    failure = "Error: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                }

                synchronized (this) {
                    job.processed++;
                    if (failure == null) {
                        job.success++;
                    } else {
                        job.failed++;
                        if (job.failures.size() < MAX_FAILURES_KEPT) {
                            job.failures.add(CgpaFailure.builder().regdno(regdno).reason(failure).build());
                        }
                    }
                }
            }
        } finally {
            synchronized (this) {
                job.running = false;
                job.finishedAt = LocalDateTime.now();
            }
            log.info("CGPA refresh job {} finished: {} ok, {} failed of {}",
                    job.id, job.success, job.failed, job.regdnos.size());
        }
    }

    // ── Read ──────────────────────────────────────────────────────────────────

    public synchronized CgpaJob getJob(String id) {
        Job job = jobs.get(id);
        if (job == null) throw new IllegalArgumentException("Refresh job not found: " + id);
        return snapshot(job);
    }

    /** Newest first. */
    public synchronized List<CgpaJob> listJobs() {
        List<CgpaJob> out = new ArrayList<>();
        for (Job j : jobs.values()) out.add(0, snapshot(j));
        return out;
    }

    private CgpaJob snapshot(Job j) {
        return CgpaJob.builder()
                .id(j.id)
                .scopeLabel(j.scopeLabel)
                .status(j.running ? "RUNNING" : "COMPLETED")
                .total(j.regdnos.size())
                .processed(j.processed)
                .success(j.success)
                .failed(j.failed)
                .requestedBy(j.requestedBy)
                .startedAt(j.startedAt == null ? null : j.startedAt.toString())
                .finishedAt(j.finishedAt == null ? null : j.finishedAt.toString())
                .failures(new ArrayList<>(j.failures))
                .build();
    }
}
