package com.trident.placement.controller;

import com.trident.placement.exception.GlobalExceptionHandler;
import com.trident.placement.service.placement.CurrentStaff;
import com.trident.placement.service.shortlist.RoundImportService;
import com.trident.placement.service.shortlist.SpreadsheetReader;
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

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RoundImportControllerTest {

    private final RoundImportService imports = mock(RoundImportService.class);
    private final SpreadsheetReader reader = mock(SpreadsheetReader.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new RoundImportController(new CurrentStaff(), reader, imports))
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
    void onlyStaffCanUseItInBothPortals() throws Exception {
        List<RequestBuilder> requests = new ArrayList<>();
        for (String p : List.of("/api/tpo", "/api/admin")) {
            String base = p + "/drives/1/shortlist/import";
            requests.add(get(base + "/template").param("round", "PI"));
            requests.add(multipart(base + "/read").file(new MockMultipartFile("file", "a.csv", "text/csv", new byte[]{65})));
            requests.add(post(base + "/preview").contentType(MediaType.APPLICATION_JSON).content("{}"));
            requests.add(post(base + "/apply").contentType(MediaType.APPLICATION_JSON).content("{}"));
        }
        for (var r : requests) mvc.perform(r).andExpect(status().isUnauthorized());
        signIn("ROLE_STUDENT");
        for (var r : requests) mvc.perform(r).andExpect(status().isForbidden());
        verifyNoInteractions(imports, reader);
        when(imports.template(any(), any())).thenReturn(new byte[0]);
        signIn("ROLE_TPO");
        for (var r : requests) mvc.perform(r).andExpect(status().isOk());
        verify(imports, times(2)).apply(eq(1L), any(), eq("me@example.edu"));
    }
}
