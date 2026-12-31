package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.tpo.TpoDashboardDtos.ActionCenter;
import com.trident.placement.dto.tpo.TpoDashboardDtos.ActivityFeed;
import com.trident.placement.dto.tpo.TpoDashboardDtos.DriveSummary;
import com.trident.placement.dto.tpo.TpoDashboardDtos.RecentDrives;
import com.trident.placement.service.TpoDashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Section endpoints for the redesigned TPO dashboard. Each section loads on its own, so a slow
 * or failing query only affects its own card.
 *
 * The existing GET /api/tpo/dashboard (TpoController) is left as it is; these are sub-paths.
 * KPIs, pipeline and branch figures come from /api/tpo/student-mgmt/stats and /branches, so the
 * dashboard and Student Management always agree.
 */
@RestController
@RequestMapping("/api/tpo/dashboard")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'TPO')")
public class TpoDashboardController {

    private final TpoDashboardService dashboardService;

    /** Drive counts for one batch, or for all batches without passoutYear. */
    @GetMapping("/drive-summary")
    public ResponseEntity<ApiResponse<DriveSummary>> driveSummary(
            @RequestParam(required = false) Long passoutYear) {
        return ResponseEntity.ok(ApiResponse.ok(dashboardService.getDriveSummary(passoutYear)));
    }

    @GetMapping("/action-center")
    public ResponseEntity<ApiResponse<ActionCenter>> actionCenter(
            @RequestParam(required = false) Long passoutYear) {
        return ResponseEntity.ok(ApiResponse.ok(dashboardService.getActionCenter(passoutYear)));
    }

    @GetMapping("/recent-drives")
    public ResponseEntity<ApiResponse<RecentDrives>> recentDrives(
            @RequestParam(required = false) Long passoutYear,
            @RequestParam(required = false) Integer limit) {
        return ResponseEntity.ok(ApiResponse.ok(dashboardService.getRecentDrives(passoutYear, limit)));
    }

    @GetMapping("/activity")
    public ResponseEntity<ApiResponse<ActivityFeed>> activity(
            @RequestParam(required = false) Long passoutYear,
            @RequestParam(required = false) Integer days,
            @RequestParam(required = false) Integer limit) {
        return ResponseEntity.ok(ApiResponse.ok(dashboardService.getActivity(passoutYear, days, limit)));
    }
}
