package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.student.StudentOfferDtos.OfferResponseRequest;
import com.trident.placement.dto.student.StudentOfferDtos.StudentOffers;
import com.trident.placement.exception.ApiException;
import com.trident.placement.service.placement.PlacementDocumentService.OpenedDocument;
import com.trident.placement.service.placement.StudentOfferService;
import com.trident.placement.service.student.CurrentStudentResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * The signed-in student's own offers. The student comes from the validated token; applicationId only
 * selects among that student's offers.
 *
 * GET  /api/student/offers
 * POST /api/student/offers/{applicationId}/response   -> accept or decline
 * POST /api/student/offers/{applicationId}/letter     -> multipart: file (PDF)
 * GET  /api/student/offers/{applicationId}/letter?inline=
 */
@RestController
@RequestMapping("/api/student/offers")
@RequiredArgsConstructor
public class StudentOfferController {

    private final CurrentStudentResolver currentStudent;
    private final StudentOfferService offers;

    @GetMapping
    public ResponseEntity<ApiResponse<StudentOffers>> list() {
        return result("Offers loaded", currentStudent.require().getRegdno());
    }

    @PostMapping("/{applicationId}/response")
    public ResponseEntity<ApiResponse<StudentOffers>> respond(@PathVariable Long applicationId,
                                                              @RequestBody OfferResponseRequest request) {
        String regdno = currentStudent.require().getRegdno();
        offers.respond(regdno, applicationId, request, currentStudent.actor());
        return result("Your response has been recorded", regdno);
    }

    @PostMapping(value = "/{applicationId}/letter", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<StudentOffers>> uploadLetter(@PathVariable Long applicationId,
                                                                   @RequestPart("file") MultipartFile file) {
        String regdno = currentStudent.require().getRegdno();
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("The file could not be read. Please try again.");
        }
        offers.uploadLetter(regdno, applicationId, content, file.getOriginalFilename(), currentStudent.actor());
        return result("Offer letter uploaded", regdno);
    }

    @GetMapping("/{applicationId}/letter")
    public ResponseEntity<InputStreamResource> letter(@PathVariable Long applicationId,
                                                      @RequestParam(defaultValue = "false") boolean inline) {
        OpenedDocument opened = offers.openLetter(currentStudent.require().getRegdno(), applicationId, inline, currentStudent.actor());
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

    private ResponseEntity<ApiResponse<StudentOffers>> result(String message, String regdno) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponse.ok(message, offers.list(regdno, currentStudent.actor())));
    }
}
