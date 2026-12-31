package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.student.StudentProfileDtos.ProfileView;
import com.trident.placement.entity.PlacementStudentDocument;
import com.trident.placement.entity.Student;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.placement.CurrentStaff;
import com.trident.placement.service.student.StudentDocumentService;
import com.trident.placement.service.student.StudentProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What a student added to their own profile (photo, resume, certificates, skills, links), read-only
 * for the placement office. Approved for TPO and administrator accounts.
 *
 * Every method calls {@code staff.require()} first: @PreAuthorize is not active in this project yet.
 * Opening a file is written to the document audit log with the caller's email.
 */
@RestController
@RequestMapping("/api/tpo/student-mgmt/students/{regdno}")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'TPO')")
public class TpoStudentDocumentController {

    private final CurrentStaff staff;
    private final StudentRepository students;
    private final StudentProfileService profiles;
    private final StudentDocumentService documents;

    @GetMapping("/own-profile")
    public ResponseEntity<ApiResponse<ProfileView>> ownProfile(@PathVariable String regdno) {
        staff.require();
        Student s = students.findByRegdno(regdno).orElseThrow(() -> ApiException.notFound("Student not found."));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(ApiResponse.ok(profiles.view(s)));
    }

    /** The photo, resume or a certificate. The document must belong to the student in the address. */
    @GetMapping("/documents/{documentId}/download")
    public ResponseEntity<InputStreamResource> download(@PathVariable String regdno, @PathVariable Long documentId,
                                                        @RequestParam(defaultValue = "false") boolean inline) {
        String actor = staff.require();
        PlacementStudentDocument doc = documents.get(regdno, documentId);
        return StudentFileResponse.of(doc, documents.open(doc, actor, inline ? "STAFF_VIEW" : "STAFF_DOWNLOAD"), inline);
    }
}
