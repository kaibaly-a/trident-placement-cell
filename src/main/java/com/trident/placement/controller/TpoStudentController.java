package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.tpo.StudentMgmtDtos.AssignRequest;
import com.trident.placement.dto.tpo.StudentMgmtDtos.AssignResult;
import com.trident.placement.dto.tpo.StudentMgmtDtos.BatchInfo;
import com.trident.placement.dto.tpo.StudentMgmtDtos.BranchRow;
import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaJob;
import com.trident.placement.dto.tpo.StudentMgmtDtos.CgpaRefreshRequest;
import com.trident.placement.dto.tpo.StudentMgmtDtos.PageResult;
import com.trident.placement.dto.tpo.StudentMgmtDtos.Profile;
import com.trident.placement.dto.tpo.StudentMgmtDtos.Stats;
import com.trident.placement.dto.tpo.StudentMgmtDtos.StudentFilter;
import com.trident.placement.service.CgpaRefreshJobService;
import com.trident.placement.service.TpoStudentActionService;
import com.trident.placement.service.TpoStudentQueryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * TPO Student Management (batch-centric).
 *
 * GET  /api/tpo/student-mgmt/batches                 -> available batches + the active one
 * GET  /api/tpo/student-mgmt/students                -> one page of students (server-side filter/sort/page)
 * GET  /api/tpo/student-mgmt/stats                   -> summary cards for the same filters
 * GET  /api/tpo/student-mgmt/branches                -> branch-wise analytics for the same batch
 * GET  /api/tpo/student-mgmt/students/export         -> CSV of ALL rows matching the filters
 * GET  /api/tpo/student-mgmt/students/{regdno}/profile
 * POST /api/tpo/student-mgmt/cgpa/refresh            -> scoped CGPA refresh job (selected students OR one batch)
 * GET  /api/tpo/student-mgmt/cgpa/jobs[/{id}]        -> refresh progress / recent history
 * POST /api/tpo/student-mgmt/bulk/assign-to-drive    -> add selected students to an open drive
 *
 * Shared filter parameters: scope (BATCH|ALUMNI|ALL|UNASSIGNED), passoutYear, admissionYear, branch,
 * placementStatus, eligibility, applicationStatus, minCgpa, maxCgpa, cgpaMissing, q, sort, dir, page, size.
 */
@RestController
@RequestMapping("/api/tpo/student-mgmt")
@RequiredArgsConstructor
@Slf4j
@PreAuthorize("hasAnyRole('ADMIN', 'TPO')")
public class TpoStudentController {

    private final TpoStudentQueryService queryService;
    private final TpoStudentActionService actionService;
    private final CgpaRefreshJobService cgpaJobService;

    @GetMapping("/batches")
    public ResponseEntity<ApiResponse<BatchInfo>> batches() {
        return ResponseEntity.ok(ApiResponse.ok(queryService.getBatches()));
    }

    @GetMapping("/students")
    public ResponseEntity<ApiResponse<PageResult>> students(@ModelAttribute StudentFilter filter) {
        return ResponseEntity.ok(ApiResponse.ok(queryService.list(filter)));
    }

    @GetMapping("/stats")
    public ResponseEntity<ApiResponse<Stats>> stats(@ModelAttribute StudentFilter filter) {
        return ResponseEntity.ok(ApiResponse.ok(queryService.getStats(filter)));
    }

    @GetMapping("/branches")
    public ResponseEntity<ApiResponse<List<BranchRow>>> branches(@ModelAttribute StudentFilter filter) {
        return ResponseEntity.ok(ApiResponse.ok(queryService.getBranchAnalytics(filter)));
    }

    @GetMapping("/students/export")
    public ResponseEntity<byte[]> export(@ModelAttribute StudentFilter filter) {
        String csv = "\uFEFF" + queryService.exportCsv(filter);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"students.csv\"")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(csv.getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/students/{regdno}/profile")
    public ResponseEntity<ApiResponse<Profile>> profile(@PathVariable String regdno) {
        return ResponseEntity.ok(ApiResponse.ok(actionService.getProfile(regdno)));
    }

    @PostMapping("/cgpa/refresh")
    public ResponseEntity<ApiResponse<CgpaJob>> refreshCgpa(@RequestBody CgpaRefreshRequest request) {
        CgpaJob job = cgpaJobService.createJob(request, currentUser());
        cgpaJobService.runJob(job.getId());   // runs in the background (@Async)
        return ResponseEntity.ok(ApiResponse.ok("CGPA refresh started", job));
    }

    @GetMapping("/cgpa/jobs")
    public ResponseEntity<ApiResponse<List<CgpaJob>>> cgpaJobs() {
        return ResponseEntity.ok(ApiResponse.ok(cgpaJobService.listJobs()));
    }

    @GetMapping("/cgpa/jobs/{id}")
    public ResponseEntity<ApiResponse<CgpaJob>> cgpaJob(@PathVariable String id) {
        return ResponseEntity.ok(ApiResponse.ok(cgpaJobService.getJob(id)));
    }

    @PostMapping("/bulk/assign-to-drive")
    public ResponseEntity<ApiResponse<AssignResult>> assignToDrive(@RequestBody AssignRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(actionService.assignToDrive(request)));
    }

    private String currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
