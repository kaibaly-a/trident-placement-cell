package com.trident.placement.controller;

import com.trident.placement.dto.student.StudentProfileDtos.ProfileView;
import com.trident.placement.entity.PlacementStudentDocument;
import com.trident.placement.entity.Student;
import com.trident.placement.exception.ApiException;
import com.trident.placement.exception.GlobalExceptionHandler;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.student.CurrentStudentResolver;
import com.trident.placement.service.student.StudentDocumentService;
import com.trident.placement.service.student.StudentProfileService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Authorization and request handling of the student profile API (no database needed). */
class StudentProfileControllerTest {

    private static final String EMAIL = "student.one@example.edu";
    private static final String REGDNO = "2101289370";

    private StudentRepository students;
    private StudentProfileService profileService;
    private StudentDocumentService documentService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        students = mock(StudentRepository.class);
        profileService = mock(StudentProfileService.class);
        documentService = mock(StudentDocumentService.class);
        Student me = new Student();
        me.setRegdno(REGDNO);
        me.setEmail(EMAIL);
        when(students.findByMsUserPrincipalName(EMAIL)).thenReturn(Optional.of(me));
        when(profileService.view(any())).thenReturn(ProfileView.builder().regdno(REGDNO).build());

        StudentProfileController controller = new StudentProfileController(
                new CurrentStudentResolver(students), profileService, documentService);
        mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String name, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                name, null, List.of(new SimpleGrantedAuthority(role))));
    }

    @Test
    void unauthenticatedRequestsAreRejected() throws Exception {
        mvc.perform(get("/api/student/profile")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/student/documents/1/download")).andExpect(status().isUnauthorized());
        verify(documentService, never()).get(anyString(), anyLong());
    }

    @Test
    void nonStudentRolesAreForbidden() throws Exception {
        signIn("tpo@example.edu", "ROLE_TPO");
        mvc.perform(get("/api/student/profile")).andExpect(status().isForbidden());
        signIn("admin@example.edu", "ROLE_ADMIN");
        mvc.perform(get("/api/student/documents/1/download")).andExpect(status().isForbidden());
    }

    @Test
    void studentWithoutRecordIsForbidden() throws Exception {
        signIn("unknown@example.edu", "ROLE_STUDENT");
        when(students.findByEmail("unknown@example.edu")).thenReturn(Optional.empty());
        mvc.perform(get("/api/student/profile")).andExpect(status().isForbidden());
    }

    @Test
    void identityComesFromTokenNotFromRequest() throws Exception {
        signIn(EMAIL, "ROLE_STUDENT");
        mvc.perform(put("/api/student/profile?regdno=9999999999").contentType("application/json")
                        .content("{\"regdno\":\"9999999999\",\"name\":\"Hacker\",\"currentLocation\":\"Pune\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.regdno").value(REGDNO));
        ArgumentCaptor<Student> who = ArgumentCaptor.forClass(Student.class);
        verify(profileService).update(who.capture(), any());
        assertEquals(REGDNO, who.getValue().getRegdno());
    }

    @Test
    void otherStudentsDocumentReturnsNotFound() throws Exception {
        signIn(EMAIL, "ROLE_STUDENT");
        when(documentService.get(REGDNO, 42L)).thenThrow(ApiException.notFound("Document not found."));
        mvc.perform(get("/api/student/documents/42/download")).andExpect(status().isNotFound());
    }

    @Test
    void downloadIsPrivateAndNotSniffable() throws Exception {
        signIn(EMAIL, "ROLE_STUDENT");
        PlacementStudentDocument doc = PlacementStudentDocument.builder().id(5L).regdno(REGDNO).documentType("RESUME")
                .originalFileName("cv.pdf").contentType("application/pdf").fileSize(4L).storageKey("k").build();
        when(documentService.get(REGDNO, 5L)).thenReturn(doc);
        when(documentService.open(eq(doc), anyString(), anyString())).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3, 4}));

        mvc.perform(get("/api/student/documents/5/download"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        mvc.perform(get("/api/student/documents/5/download?inline=true"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("inline")));
    }

    @Test
    void uploadRejectsUnknownTypeAndEmptyFile() throws Exception {
        signIn(EMAIL, "ROLE_STUDENT");
        MockMultipartFile file = new MockMultipartFile("file", "cv.pdf", "application/pdf", new byte[]{1});
        mvc.perform(multipart("/api/student/documents/upload").file(file).param("type", "PROFILE_PHOTO"))
                .andExpect(status().isBadRequest());
        MockMultipartFile empty = new MockMultipartFile("file", "cv.pdf", "application/pdf", new byte[0]);
        mvc.perform(multipart("/api/student/documents/upload").file(empty).param("type", "RESUME"))
                .andExpect(status().isBadRequest());
        verify(documentService, never()).upload(any(), any(), any(), any(), any(), any());
    }
}
