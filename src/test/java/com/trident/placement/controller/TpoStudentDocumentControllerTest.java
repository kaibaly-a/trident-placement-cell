package com.trident.placement.controller;

import com.trident.placement.dto.student.StudentProfileDtos.ProfileView;
import com.trident.placement.entity.PlacementStudentDocument;
import com.trident.placement.entity.Student;
import com.trident.placement.exception.ApiException;
import com.trident.placement.exception.GlobalExceptionHandler;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.placement.CurrentStaff;
import com.trident.placement.service.student.StudentDocumentService;
import com.trident.placement.service.student.StudentProfileService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Who may open a student's own profile and documents. */
class TpoStudentDocumentControllerTest {

    private static final String BASE = "/api/tpo/student-mgmt/students/REG1";

    private final StudentRepository students = mock(StudentRepository.class);
    private final StudentProfileService profiles = mock(StudentProfileService.class);
    private final StudentDocumentService documents = mock(StudentDocumentService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        Student s = new Student();
        s.setRegdno("REG1");
        when(students.findByRegdno("REG1")).thenReturn(Optional.of(s));
        when(profiles.view(s)).thenReturn(ProfileView.builder().regdno("REG1").build());
        PlacementStudentDocument doc = PlacementStudentDocument.builder().id(5L).regdno("REG1").documentType("RESUME")
                .originalFileName("cv.pdf").contentType("application/pdf").fileSize(3L).build();
        when(documents.get("REG1", 5L)).thenReturn(doc);
        when(documents.get("REG1", 6L)).thenThrow(ApiException.notFound("Document not found."));
        when(documents.open(any(), any(), any())).thenAnswer(i -> new ByteArrayInputStream("PDF".getBytes()));
        mvc = MockMvcBuilders.standaloneSetup(new TpoStudentDocumentController(new CurrentStaff(), students, profiles, documents))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "me@example.edu", null, List.of(new SimpleGrantedAuthority(role))));
    }

    @Test
    void onlyStaffGetIn() throws Exception {
        for (String path : List.of("/own-profile", "/documents/5/download")) {
            SecurityContextHolder.clearContext();
            mvc.perform(get(BASE + path)).andExpect(status().isUnauthorized());
            signIn("ROLE_STUDENT");
            mvc.perform(get(BASE + path)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(students, profiles, documents);
        for (String role : List.of("ROLE_TPO", "ROLE_ADMIN")) {
            signIn(role);
            mvc.perform(get(BASE + "/own-profile")).andExpect(status().isOk()).andExpect(jsonPath("$.data.regdno").value("REG1"));
            mvc.perform(get(BASE + "/documents/5/download")).andExpect(status().isOk());
        }
    }

    @Test
    void openingAFileIsPrivateAndRecordedWithTheCallersEmail() throws Exception {
        signIn("ROLE_TPO");
        mvc.perform(get(BASE + "/documents/5/download?inline=true")).andExpect(content().string("PDF"))
                .andExpect(header().string("Content-Disposition", containsString("inline")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        verify(documents).open(any(), eq("me@example.edu"), eq("STAFF_VIEW"));
        mvc.perform(get(BASE + "/documents/5/download"))
                .andExpect(header().string("Content-Disposition", containsString("attachment")));
        verify(documents).open(any(), eq("me@example.edu"), eq("STAFF_DOWNLOAD"));
    }

    @Test
    void anotherStudentsDocumentIsNotFoundAndStaffCannotDelete() throws Exception {
        signIn("ROLE_TPO");
        mvc.perform(get(BASE + "/documents/6/download")).andExpect(status().isNotFound());
        mvc.perform(get("/api/tpo/student-mgmt/students/NOBODY/own-profile")).andExpect(status().isNotFound());
        mvc.perform(delete(BASE + "/documents/5/download"));
        verify(documents, never()).delete(any(), any(), any());
    }
}
