package com.trident.placement.controller;

import com.trident.placement.dto.tpo.StudentMgmtDtos.ResumeExportSummary;
import com.trident.placement.exception.GlobalExceptionHandler;
import com.trident.placement.service.ResumeExportService;
import com.trident.placement.service.placement.CurrentStaff;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ResumeExportControllerTest {

    private static final String URL = "/api/tpo/student-mgmt/students/export-with-resumes";
    private static final String BODY = "{\"selectAllMatching\":false,\"regdnos\":[\"REG1\"]}";

    private final ResumeExportService exports = mock(ResumeExportService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ResumeExportController(new CurrentStaff(), exports))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "me@example.edu", null, List.of(new SimpleGrantedAuthority(role))));
    }

    @Test
    void studentsAndVisitorsAreRefused() throws Exception {
        for (String url : List.of(URL, URL + "/summary")) {
            SecurityContextHolder.clearContext();
            mvc.perform(post(url).contentType("application/json").content(BODY)).andExpect(status().isUnauthorized());
            signIn("ROLE_STUDENT");
            mvc.perform(post(url).contentType("application/json").content(BODY)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(exports);
    }

    @Test
    void theTemporaryFileIsGoneAfterSending() throws Exception {
        signIn("ROLE_TPO");
        Path zip = Files.createTempFile("test-", ".zip");
        Files.writeString(zip, "ZIP");
        when(exports.export(any(), eq("me@example.edu"))).thenReturn(zip);
        when(exports.summary(any())).thenReturn(ResumeExportSummary.builder().students(1).build());
        mvc.perform(post(URL).contentType("application/json").content(BODY)).andExpect(status().isOk())
                .andExpect(content().string("ZIP")).andExpect(header().longValue("Content-Length", 3))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
        assertFalse(Files.exists(zip));
        mvc.perform(post(URL + "/summary").contentType("application/json").content(BODY))
                .andExpect(jsonPath("$.data.students").value(1));
    }
}
