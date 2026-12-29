package com.trident.placement.service;

import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaFailure;
import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaJob;
import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaRefreshRequest;
import com.trident.placement.entity.Student;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.bput.BputException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Scoped, observable CGPA refresh for the TPO portal.
 *
 * Unlike the legacy "refresh all" (every student admitted 3+ years ago, alumni included),
 * a job here ALWAYS has an explicit scope: either the students the TPO selected, or ONE batch
 * (optionally one branch of it). There is intentionally no "everyone" option.
 *
 * It reuses the existing BPUT integration (CgpaEligibilityService.fetchCgpaForStudent /
 * storeCgpa). One job runs at a time, with a bounded number of parallel BPUT requests.
 *
 * Job history is kept in memory (last {@value #MAX_JOBS_KEPT} jobs) and is lost when the server
 * restarts. The durable per-student "last refreshed" time is student_cgpa.updated_at.
 */
@Service
@Slf4j
public class CgpaRefreshJobService {

    public static final int MAX_STUDENTS_PER_JOB = 3000;
    private static final int MAX_JOBS_KEPT = 20;
    private static final int MAX_FAILURES_KEPT = 300;

    private final StudentRepository studentRepository;
    private final CgpaEligibilityService cgpaEligibilityService;
    private final Executor bputRefreshExecutor;

    public CgpaRefreshJobService(
            StudentRepository studentRepository,
            CgpaEligibilityService cgpaEligibilityService,
            @Qualifier("bputRefreshExecutor") Executor bputRefreshExecutor) {
        this.studentRepository = studentRepository;
        this.cgpaEligibilityService = cgpaEligibilityService;
        this.bputRefreshExecutor = bputRefreshExecutor;
    }

    private static class Job {
        String id;
        String scopeLabel;
        String requestedBy;
        LocalDateTime startedAt;
        LocalDateTime finishedAt;
        boolean running = true;
        List<String> regdnos = new ArrayList<>();
        List<Student> students = new ArrayList<>();
        int processed;
        int success;
        int failed;
        List<CgpaFailure> failures = new ArrayList<>();
        /** Students in a row for whom the BPUT website did not answer. */
        final AtomicInteger unavailable = new AtomicInteger();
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
        for (Student student : students) job.regdnos.add(student.getRegdno());
        job.students.addAll(students);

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
            CompletableFuture<?>[] refreshes = job.students.stream()
                    .map(student -> CompletableFuture.runAsync(
                            () -> refreshStudent(job, student), bputRefreshExecutor))
                    .toArray(CompletableFuture[]::new);
            CompletableFuture.allOf(refreshes).join();
        } finally {
            job.students.clear();
            synchronized (this) {
                job.running = false;
                job.finishedAt = LocalDateTime.now();
            }
            log.info("CGPA refresh job {} finished: {} ok, {} failed of {}",
                    job.id, job.success, job.failed, job.regdnos.size());
        }
    }

    private void refreshStudent(Job job, Student student) {
        String regdno = student.getRegdno();
        String failure = null;
        try {
            if (job.unavailable.get() >= CgpaEligibilityService.STOP_AFTER) {
                failure = "Not tried: the BPUT results website stopped responding.";
            } else {
                BigDecimal cgpa = cgpaEligibilityService.fetchCgpaForStudent(student);
                cgpaEligibilityService.storeCgpa(regdno, cgpa);
                job.unavailable.set(0);
            }
        } catch (BputException ex) {
            failure = ex.getMessage();
            if (ex.isUnavailable()) job.unavailable.incrementAndGet();
            else job.unavailable.set(0);
        } catch (Exception ex) {
            log.error("CGPA refresh of {} failed", regdno, ex);
            failure = "The CGPA could not be saved.";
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
