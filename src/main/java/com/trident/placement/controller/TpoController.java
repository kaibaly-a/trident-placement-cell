package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.tpo.TpoAnalyticsResponse;
import com.trident.placement.dto.tpo.TpoDashboardResponse;
import com.trident.placement.dto.tpo.UnplacedStudentsResponse;
import com.trident.placement.service.TpoAnalyticsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * TPO portal: dashboard, placement analytics and the unplaced-students tracker.
 *
 * Drives, applications, students, shortlisting and job descriptions are NOT here:
 * those controllers already exist and are also served under /api/tpo/... (see the
 * @RequestMapping aliases on the Admin*Controller / ShortlistController / DriveJDController).
 *
 * GET /api/tpo/dashboard                 -> KPIs, action alerts, upcoming deadlines
 * GET /api/tpo/analytics                 -> branch-wise / company-wise / package statistics
 * GET /api/tpo/placement/unplaced        -> cohort students with no offer yet
 *
 * All accept ?passoutYear=2027. When omitted, the batch currently in its placement
 * season is used.
 */
@RestController
@RequestMapping("/api/tpo")
@RequiredArgsConstructor
@Slf4j
@PreAuthorize("hasAnyRole('ADMIN', 'TPO')")
public class TpoController {

    private final TpoAnalyticsService tpoAnalyticsService;

    @GetMapping("/dashboard")
    public ResponseEntity<ApiResponse<TpoDashboardResponse>> getDashboard(
            @RequestParam(required = false) Long passoutYear) {
        return ResponseEntity.ok(ApiResponse.ok(tpoAnalyticsService.getDashboard(passoutYear)));
    }

    @GetMapping("/analytics")
    public ResponseEntity<ApiResponse<TpoAnalyticsResponse>> getAnalytics(
            @RequestParam(required = false) Long passoutYear) {
        return ResponseEntity.ok(ApiResponse.ok(tpoAnalyticsService.getAnalytics(passoutYear)));
    }

    @GetMapping("/placement/unplaced")
    public ResponseEntity<ApiResponse<UnplacedStudentsResponse>> getUnplaced(
            @RequestParam(required = false) Long passoutYear) {
        return ResponseEntity.ok(ApiResponse.ok(tpoAnalyticsService.getUnplacedStudents(passoutYear)));
    }
}
