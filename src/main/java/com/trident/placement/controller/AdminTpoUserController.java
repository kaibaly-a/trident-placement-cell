package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.admin.EligibilityDtos.InstitutionRequest;
import com.trident.placement.dto.admin.TpoUserCreateRequest;
import com.trident.placement.dto.admin.TpoUserResponse;
import com.trident.placement.service.TpoUserService;
import com.trident.placement.service.placement.CurrentStaff;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Admin: manage TPO accounts.  ADMIN only.
 *
 * GET   /api/admin/tpo-users               -> list TPO accounts
 * POST  /api/admin/tpo-users               -> create a TPO account
 * PATCH /api/admin/tpo-users/{id}/institution -> default institution on the drive form
 * PATCH /api/admin/tpo-users/{id}/status   -> enable / disable (toggle)
 */
@RestController
@RequestMapping("/api/admin/tpo-users")
@RequiredArgsConstructor
@Slf4j
@PreAuthorize("hasRole('ADMIN')")
public class AdminTpoUserController {

    private final TpoUserService tpoUserService;
    private final CurrentStaff currentStaff;

    @GetMapping
    public ResponseEntity<ApiResponse<List<TpoUserResponse>>> list() {
        return ResponseEntity.ok(ApiResponse.ok(tpoUserService.listTpoUsers()));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<TpoUserResponse>> create(
            @Valid @RequestBody TpoUserCreateRequest request) {
        TpoUserResponse created = tpoUserService.createTpoUser(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("TPO account created", created));
    }

    @PatchMapping("/{id}/institution")
    public ResponseEntity<ApiResponse<TpoUserResponse>> setInstitution(
            @PathVariable Long id, @Valid @RequestBody InstitutionRequest request) {
        currentStaff.requireAdmin();
        return ResponseEntity.ok(ApiResponse.ok("Institution updated",
                tpoUserService.setInstitution(id, request.getInstitution())));
    }

    @PatchMapping("/{id}/status")
    public ResponseEntity<ApiResponse<TpoUserResponse>> toggleStatus(@PathVariable Long id) {
        TpoUserResponse updated = tpoUserService.toggleActive(id);
        return ResponseEntity.ok(ApiResponse.ok(
                "Account " + (updated.isActive() ? "enabled" : "disabled"), updated));
    }
}
