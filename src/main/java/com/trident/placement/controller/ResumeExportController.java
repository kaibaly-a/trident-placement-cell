package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.tpo.StudentMgmtDtos.ResumeExportSummary;
import com.trident.placement.dto.tpo.StudentMgmtDtos.StudentSelection;
import com.trident.placement.service.ResumeExportService;
import com.trident.placement.service.placement.CurrentStaff;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Students with their resumes in one ZIP, for sending to a company. TPO and administrators only.
 * Every method calls {@code staff.require()} first: @PreAuthorize is not active in this project yet.
 */
@RestController
@RequestMapping("/api/tpo/student-mgmt/students/export-with-resumes")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'TPO')")
public class ResumeExportController {

    private final CurrentStaff staff;
    private final ResumeExportService exports;

    @PostMapping("/summary")
    public ResponseEntity<ApiResponse<ResumeExportSummary>> summary(@RequestBody StudentSelection selection) {
        staff.require();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(exports.summary(selection)));
    }

    @PostMapping
    public ResponseEntity<InputStreamResource> download(@RequestBody StudentSelection selection) throws IOException {
        Path zip = exports.export(selection, staff.require());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .contentLength(Files.size(zip))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"students_with_resumes.zip\"")
                // The temporary file is deleted as soon as it has been sent, or the connection drops.
                .body(new InputStreamResource(Files.newInputStream(zip, StandardOpenOption.DELETE_ON_CLOSE)));
    }
}
