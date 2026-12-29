package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.admin.DriveEditDtos.*;
import com.trident.placement.service.DriveEditService;
import com.trident.placement.service.placement.CurrentStaff;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Editing a drive, for both portals (/api/admin and /api/tpo).
 *
 * GET  .../{id}/edit           -> current values, and what is locked
 * POST .../{id}/edit/preview   -> old and new values and the effect on students (nothing is saved)
 * PUT  .../{id}/edit           -> saves all of it, or nothing
 * GET  .../{id}/history        -> who changed what
 *
 * Every method calls {@code staff.require()} first: @PreAuthorize is not active in this project yet.
 */
@RestController
@RequestMapping({"/api/admin/drives/{driveId}", "/api/tpo/drives/{driveId}"})
@RequiredArgsConstructor
public class DriveEditController {

    private final CurrentStaff staff;
    private final DriveEditService edits;

    @GetMapping("/edit")
    public ResponseEntity<ApiResponse<State>> state(@PathVariable Long driveId) {
        staff.require();
        return ResponseEntity.ok(ApiResponse.ok(edits.state(driveId)));
    }

    @PostMapping("/edit/preview")
    public ResponseEntity<ApiResponse<Preview>> preview(@PathVariable Long driveId, @RequestBody Form form) {
        staff.require();
        return ResponseEntity.ok(ApiResponse.ok(edits.preview(driveId, form)));
    }

    @PutMapping("/edit")
    public ResponseEntity<ApiResponse<SaveResult>> save(@PathVariable Long driveId, @RequestBody SaveRequest request) {
        String actor = staff.require();
        return ResponseEntity.ok(ApiResponse.ok(edits.save(driveId, request, actor)));
    }

    @GetMapping("/history")
    public ResponseEntity<ApiResponse<List<HistoryEntry>>> history(@PathVariable Long driveId) {
        staff.require();
        return ResponseEntity.ok(ApiResponse.ok(edits.history(driveId)));
    }
}
