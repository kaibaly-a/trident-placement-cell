package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.student.StudentProfileDtos.CgpaRefreshResult;
import com.trident.placement.dto.student.StudentProfileDtos.DocumentView;
import com.trident.placement.dto.student.StudentProfileDtos.ProfileUpdateRequest;
import com.trident.placement.dto.student.StudentProfileDtos.ProfileView;
import com.trident.placement.dto.student.StudentProfileDtos.SkillRequest;
import com.trident.placement.entity.PlacementStudentDocument;
import com.trident.placement.entity.PlacementStudentDocument.Type;
import com.trident.placement.entity.Student;
import com.trident.placement.exception.ApiException;
import com.trident.placement.service.student.CurrentStudentResolver;
import com.trident.placement.service.student.StudentDocumentService;
import com.trident.placement.service.student.StudentProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * The signed-in student's own profile, skills, documents and CGPA refresh.
 *
 * Every handler resolves the student from the validated Azure AD token; no path or body field
 * identifies the student. Files are streamed only through these endpoints (never as public URLs).
 * The existing GET /api/profile used by other student pages is unchanged.
 */
@RestController
@RequestMapping("/api/student")
@RequiredArgsConstructor
public class StudentProfileController {

    private final CurrentStudentResolver currentStudent;
    private final StudentProfileService profileService;
    private final StudentDocumentService documentService;

    // ── profile ──────────────────────────────────────────────────────────────

    @GetMapping("/profile")
    public ResponseEntity<ApiResponse<ProfileView>> getProfile() {
        Student s = currentStudent.require();
        return noStore(ApiResponse.ok("Profile loaded", profileService.view(s)));
    }

    @PutMapping("/profile")
    public ResponseEntity<ApiResponse<ProfileView>> updateProfile(@RequestBody ProfileUpdateRequest request) {
        Student s = currentStudent.require();
        profileService.update(s, request);
        return noStore(ApiResponse.ok("Profile updated", profileService.view(s)));
    }

    // ── skills ───────────────────────────────────────────────────────────────

    @PostMapping("/profile/skills")
    public ResponseEntity<ApiResponse<ProfileView>> addSkill(@RequestBody SkillRequest request) {
        Student s = currentStudent.require();
        profileService.addSkill(s, request);
        return noStore(ApiResponse.ok("Skill added", profileService.view(s)));
    }

    @PutMapping("/profile/skills/{skillId}")
    public ResponseEntity<ApiResponse<ProfileView>> updateSkill(@PathVariable Long skillId, @RequestBody SkillRequest request) {
        Student s = currentStudent.require();
        profileService.updateSkill(s, skillId, request);
        return noStore(ApiResponse.ok("Skill updated", profileService.view(s)));
    }

    @DeleteMapping("/profile/skills/{skillId}")
    public ResponseEntity<ApiResponse<ProfileView>> deleteSkill(@PathVariable Long skillId) {
        Student s = currentStudent.require();
        profileService.deleteSkill(s, skillId);
        return noStore(ApiResponse.ok("Skill removed", profileService.view(s)));
    }

    // ── CGPA ─────────────────────────────────────────────────────────────────

    @PostMapping("/profile/cgpa/refresh")
    public ResponseEntity<ApiResponse<CgpaRefreshResult>> refreshCgpa() {
        Student s = currentStudent.require();
        CgpaRefreshResult result = profileService.refreshCgpa(s);
        result.setProfile(profileService.view(s));
        return noStore(ApiResponse.ok(result.getMessage(), result));
    }

    // ── photo ────────────────────────────────────────────────────────────────

    @PostMapping(value = "/profile/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<ProfileView>> uploadPhoto(@RequestPart("file") MultipartFile file) {
        Student s = currentStudent.require();
        documentService.upload(s.getRegdno(), Type.PROFILE_PHOTO, bytes(file), file.getOriginalFilename(), null,
                currentStudent.actor());
        return noStore(ApiResponse.ok("Photo updated", profileService.view(s)));
    }

    @GetMapping("/profile/photo")
    public ResponseEntity<InputStreamResource> getPhoto() {
        Student s = currentStudent.require();
        PlacementStudentDocument photo = documentService.currentPhoto(s.getRegdno());
        return stream(photo, true, "VIEW_PHOTO");
    }

    // ── documents ────────────────────────────────────────────────────────────

    @GetMapping("/documents")
    public ResponseEntity<ApiResponse<List<DocumentView>>> listDocuments() {
        Student s = currentStudent.require();
        return noStore(ApiResponse.ok("Documents loaded", profileService.view(s).getDocuments()));
    }

    /** type = RESUME | CERTIFICATE (use /profile/photo for the photo). */
    @PostMapping(value = "/documents/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<ProfileView>> uploadDocument(@RequestPart("file") MultipartFile file,
                                                                   @RequestParam("type") String type,
                                                                   @RequestParam(value = "title", required = false) String title) {
        Student s = currentStudent.require();
        Type t = parseDocumentType(type);
        documentService.upload(s.getRegdno(), t, bytes(file), file.getOriginalFilename(), title, currentStudent.actor());
        return noStore(ApiResponse.ok(t == Type.RESUME ? "Resume saved" : "Certificate uploaded", profileService.view(s)));
    }

    /** inline=true opens the PDF in the browser (preview); otherwise it is downloaded. */
    @GetMapping("/documents/{documentId}/download")
    public ResponseEntity<InputStreamResource> download(@PathVariable Long documentId,
                                                        @RequestParam(value = "inline", defaultValue = "false") boolean inline) {
        Student s = currentStudent.require();
        PlacementStudentDocument doc = documentService.get(s.getRegdno(), documentId);
        return stream(doc, inline, inline ? "PREVIEW" : "DOWNLOAD");
    }

    @DeleteMapping("/documents/{documentId}")
    public ResponseEntity<ApiResponse<ProfileView>> deleteDocument(@PathVariable Long documentId) {
        Student s = currentStudent.require();
        documentService.delete(s.getRegdno(), documentId, currentStudent.actor());
        return noStore(ApiResponse.ok("Document deleted", profileService.view(s)));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private ResponseEntity<InputStreamResource> stream(PlacementStudentDocument doc, boolean inline, String purpose) {
        InputStreamResource body = new InputStreamResource(documentService.open(doc, currentStudent.actor(), purpose));
        ContentDisposition disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(doc.getOriginalFileName(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(doc.getContentType()))
                .contentLength(doc.getFileSize())
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src 'self' data:")
                .body(body);
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }

    private static byte[] bytes(MultipartFile file) {
        if (file == null || file.isEmpty()) throw ApiException.badRequest("Choose a file to upload.");
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("The file could not be read. Please try again.");
        }
    }

    private static Type parseDocumentType(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (Type.RESUME.name().equals(v)) return Type.RESUME;
        if (Type.CERTIFICATE.name().equals(v)) return Type.CERTIFICATE;
        throw ApiException.badRequest("Document type must be RESUME or CERTIFICATE.");
    }
}
