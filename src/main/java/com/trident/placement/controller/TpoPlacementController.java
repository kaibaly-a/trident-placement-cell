package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.tpo.PlacementDtos.*;
import com.trident.placement.exception.ApiException;
import com.trident.placement.service.placement.CurrentStaff;
import com.trident.placement.service.placement.PlacementDocumentService;
import com.trident.placement.service.placement.PlacementDocumentService.OpenedDocument;
import com.trident.placement.service.placement.PlacementOfferService;
import com.trident.placement.service.placement.PlacementQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Placed Students: offer and joining tracking for selected applications.
 *
 * GET    /api/tpo/placements                                          -> one page + batch summary
 * GET    /api/tpo/placements/export                                   -> CSV of all matching rows
 * GET    /api/tpo/placements/{applicationId}                          -> details, documents, history
 * PUT    /api/tpo/placements/{applicationId}                          -> record the offer / update details
 * POST   /api/tpo/placements/{applicationId}/offer-status
 * POST   /api/tpo/placements/{applicationId}/verification
 * POST   /api/tpo/placements/{applicationId}/joining-status
 * POST   /api/tpo/placements/{applicationId}/documents                -> multipart: file, type
 * GET    /api/tpo/placements/{applicationId}/documents/{id}/download
 * POST   /api/tpo/placements/{applicationId}/documents/{id}/verification
 * DELETE /api/tpo/placements/{applicationId}/documents/{id}?reason=
 *
 * Every method calls {@code staff.require()} first: @PreAuthorize is not active in this project yet.
 */
@RestController
@RequestMapping("/api/tpo/placements")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'TPO')")
public class TpoPlacementController {

    private final CurrentStaff staff;
    private final PlacementQueryService query;
    private final PlacementOfferService placements;
    private final PlacementDocumentService documents;

    @GetMapping
    public ResponseEntity<ApiResponse<PlacementPage>> list(@ModelAttribute PlacementFilter filter) {
        staff.require();
        return noStore(ApiResponse.ok(query.list(filter)));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@ModelAttribute PlacementFilter filter) {
        staff.require();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"placed_students.csv\"")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(("\uFEFF" + query.exportCsv(filter)).getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/{applicationId}")
    public ResponseEntity<ApiResponse<PlacementDetail>> detail(@PathVariable Long applicationId) {
        staff.require();
        return noStore(ApiResponse.ok(placements.detail(applicationId)));
    }

    @PutMapping("/{applicationId}")
    public ResponseEntity<ApiResponse<PlacementDetail>> saveDetails(@PathVariable Long applicationId,
                                                                    @RequestBody OfferDetailsRequest request) {
        placements.saveDetails(applicationId, request, staff.require());
        return updated("Offer details saved", applicationId);
    }

    @PostMapping("/{applicationId}/offer-status")
    public ResponseEntity<ApiResponse<PlacementDetail>> offerStatus(@PathVariable Long applicationId,
                                                                    @RequestBody StatusRequest request) {
        placements.changeOfferStatus(applicationId, request, staff.require());
        return updated("Offer status updated", applicationId);
    }

    @PostMapping("/{applicationId}/verification")
    public ResponseEntity<ApiResponse<PlacementDetail>> verification(@PathVariable Long applicationId,
                                                                     @RequestBody VerifyOfferRequest request) {
        placements.verifyOffer(applicationId, request, staff.require());
        return updated(Boolean.TRUE.equals(request.getVerified()) ? "Offer verified" : "Verification removed", applicationId);
    }

    @PostMapping("/{applicationId}/joining-status")
    public ResponseEntity<ApiResponse<PlacementDetail>> joiningStatus(@PathVariable Long applicationId,
                                                                      @RequestBody StatusRequest request) {
        placements.changeJoiningStatus(applicationId, request, staff.require());
        return updated("Joining status updated", applicationId);
    }

    @PostMapping(value = "/{applicationId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<PlacementDetail>> upload(@PathVariable Long applicationId,
                                                               @RequestPart("file") MultipartFile file,
                                                               @RequestParam("type") String type) {
        String actor = staff.require();
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("The file could not be read. Please try again.");
        }
        documents.upload(applicationId, type, content, file.getOriginalFilename(), actor);
        return updated("Document uploaded", applicationId);
    }

    @GetMapping("/{applicationId}/documents/{documentId}/download")
    public ResponseEntity<InputStreamResource> download(@PathVariable Long applicationId, @PathVariable Long documentId,
                                                        @RequestParam(defaultValue = "false") boolean inline) {
        OpenedDocument opened = documents.open(applicationId, documentId, inline, staff.require());
        ContentDisposition disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(opened.document().getOriginalFileName(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(opened.document().getContentType()))
                .contentLength(opened.document().getFileSize())
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src 'self' data:")
                .body(new InputStreamResource(opened.content()));
    }

    @PostMapping("/{applicationId}/documents/{documentId}/verification")
    public ResponseEntity<ApiResponse<PlacementDetail>> verifyDocument(@PathVariable Long applicationId,
                                                                       @PathVariable Long documentId,
                                                                       @RequestBody VerifyDocumentRequest request) {
        documents.verify(applicationId, documentId, request, staff.require());
        return updated("Document updated", applicationId);
    }

    @DeleteMapping("/{applicationId}/documents/{documentId}")
    public ResponseEntity<ApiResponse<PlacementDetail>> deleteDocument(@PathVariable Long applicationId,
                                                                       @PathVariable Long documentId,
                                                                       @RequestParam(required = false) String reason) {
        documents.delete(applicationId, documentId, reason, staff.require());
        return updated("Document removed", applicationId);
    }

    private ResponseEntity<ApiResponse<PlacementDetail>> updated(String message, Long applicationId) {
        return noStore(ApiResponse.ok(message, placements.detail(applicationId)));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }
}
