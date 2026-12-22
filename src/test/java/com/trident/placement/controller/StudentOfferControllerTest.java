package com.trident.placement.controller;

import com.trident.placement.entity.Student;
import com.trident.placement.exception.GlobalExceptionHandler;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.placement.StudentOfferService;
import com.trident.placement.service.student.CurrentStudentResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StudentOfferControllerTest {

    private final StudentRepository students = mock(StudentRepository.class);
    private final StudentOfferService offers = mock(StudentOfferService.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new StudentOfferController(new CurrentStudentResolver(students), offers))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "me@example.edu", null, List.of(new SimpleGrantedAuthority(role))));
    }

    private static List<RequestBuilder> requests() {
        return List.of(get("/api/student/offers"),
                post("/api/student/offers/7/response").contentType(MediaType.APPLICATION_JSON).content("{\"accepted\":true}"),
                multipart("/api/student/offers/7/letter").file(new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[]{1})),
                get("/api/student/offers/7/letter"));
    }

    @Test
    void onlyStudentsCanUseIt() throws Exception {
        for (var r : requests()) mvc.perform(r).andExpect(status().isUnauthorized());
        signIn("ROLE_TPO");
        for (var r : requests()) mvc.perform(r).andExpect(status().isForbidden());
        verifyNoInteractions(offers);
    }

    @Test
    void registrationNumberComesFromTheAccountNotTheRequest() throws Exception {
        Student me = new Student();
        me.setRegdno("R1");
        when(students.findByMsUserPrincipalName("me@example.edu")).thenReturn(Optional.of(me));
        signIn("ROLE_STUDENT");
        mvc.perform(post("/api/student/offers/7/response").param("regdno", "R2").contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":1,\"accepted\":true,\"regdno\":\"R2\"}")).andExpect(status().isOk());
        verify(offers).respond(eq("R1"), eq(7L), any(), eq("me@example.edu"));
    }
}
