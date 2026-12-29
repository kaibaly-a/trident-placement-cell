package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.admin.RoundImportDtos.*;
import com.trident.placement.exception.ApiException;
import com.trident.placement.service.placement.CurrentStaff;
import com.trident.placement.service.shortlist.RoundImportService;
import com.trident.placement.service.shortlist.SpreadsheetReader;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * Bulk entry of a round's results, for both portals (/api/admin and /api/tpo).
 *
 * GET  .../shortlist/import/template?round=   -> XLSX with this drive's applicants
 * POST .../shortlist/import/read              -> multipart: file, sheet?  (cells only; nothing is stored)
 * POST .../shortlist/import/preview           -> what each row would do (nothing is saved)
 * POST .../shortlist/import/apply             -> saves the reviewed results, all or nothing
 *
 * Every method calls {@code staff.require()} first: @PreAuthorize is not active in this project yet.
 */
@RestController
@RequestMapping({"/api/admin/drives/{driveId}/shortlist/import", "/api/tpo/drives/{driveId}/shortlist/import"})
@RequiredArgsConstructor
public class RoundImportController {

    private final CurrentStaff staff;
    private final SpreadsheetReader reader;
    private final RoundImportService imports;

    @GetMapping("/template")
    public ResponseEntity<byte[]> template(@PathVariable Long driveId, @RequestParam String round) {
        staff.require();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"results-template.xlsx\"")
                .body(imports.template(driveId, round));
    }

    @PostMapping(value = "/read", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<SheetData>> read(@PathVariable Long driveId, @RequestPart("file") MultipartFile file,
                                                       @RequestParam(required = false) String sheet) {
        staff.require();
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("The file could not be read. Please try again.");
        }
        return ResponseEntity.ok(ApiResponse.ok(reader.read(content, sheet)));
    }

    @PostMapping("/preview")
    public ResponseEntity<ApiResponse<List<PreviewRow>>> preview(@PathVariable Long driveId, @RequestBody PreviewRequest request) {
        staff.require();
        return ResponseEntity.ok(ApiResponse.ok(imports.preview(driveId, request)));
    }

    @PostMapping("/apply")
    public ResponseEntity<ApiResponse<ApplyResult>> apply(@PathVariable Long driveId, @RequestBody ApplyRequest request) {
        String actor = staff.require();
        return ResponseEntity.ok(ApiResponse.ok(imports.apply(driveId, request, actor)));
    }
}
