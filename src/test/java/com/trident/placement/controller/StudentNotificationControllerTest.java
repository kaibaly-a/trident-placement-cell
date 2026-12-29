package com.trident.placement.controller;

import com.trident.placement.entity.Student;
import com.trident.placement.exception.ApiException;
import com.trident.placement.exception.GlobalExceptionHandler;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.student.CurrentStudentResolver;
import com.trident.placement.service.student.StudentNotificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StudentNotificationControllerTest {

    private final StudentRepository students = mock(StudentRepository.class);
    private final StudentNotificationService service = mock(StudentNotificationService.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new StudentNotificationController(service, new CurrentStudentResolver(students)))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "me@example.edu", null, List.of(new SimpleGrantedAuthority(role))));
    }

    private void signInStudent() {
        Student me = new Student();
        me.setRegdno("R1");
        when(students.findByMsUserPrincipalName("me@example.edu")).thenReturn(Optional.of(me));
        signIn("ROLE_STUDENT");
    }

    @Test
    void onlyStudentsCanUseIt() throws Exception {
        List<RequestBuilder> requests = List.of(get("/api/student/notifications"),
                get("/api/student/notifications/unread-count"),
                put("/api/student/notifications/5/read"), put("/api/student/notifications/read-all"));
        for (var r : requests) mvc.perform(r).andExpect(status().isUnauthorized());
        signIn("ROLE_TPO");
        for (var r : requests) mvc.perform(r).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void marksOnlyTheSignedInStudentsNotifications() throws Exception {
        signInStudent();
        when(service.markRead("R1", "R5")).thenReturn(2L);
        when(service.markRead("R1", "N6")).thenThrow(ApiException.notFound("Notification not found."));
        mvc.perform(put("/api/student/notifications/R5/read").param("regdno", "R2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unread").value(2));
        mvc.perform(put("/api/student/notifications/N6/read")).andExpect(status().isNotFound());
        mvc.perform(put("/api/student/notifications/read-all"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unread").value(0));
        verify(service).markAllRead("R1");
    }
}
