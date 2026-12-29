package com.trident.placement.controller;

import com.trident.placement.exception.GlobalExceptionHandler;
import com.trident.placement.service.DriveEditService;
import com.trident.placement.service.placement.CurrentStaff;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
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

class DriveEditControllerTest {

    private final DriveEditService edits = mock(DriveEditService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new DriveEditController(new CurrentStaff(), edits))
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
            String base = p + "/drives/1";
            requests.add(get(base + "/edit"));
            requests.add(get(base + "/history"));
            requests.add(post(base + "/edit/preview").contentType(MediaType.APPLICATION_JSON).content("{}"));
            requests.add(put(base + "/edit").contentType(MediaType.APPLICATION_JSON).content("{}"));
        }
        for (var r : requests) mvc.perform(r).andExpect(status().isUnauthorized());
        signIn("ROLE_STUDENT");
        for (var r : requests) mvc.perform(r).andExpect(status().isForbidden());
        verifyNoInteractions(edits);
        signIn("ROLE_TPO");
        for (var r : requests) mvc.perform(r).andExpect(status().isOk());
        verify(edits, times(2)).save(eq(1L), any(), eq("me@example.edu"));
    }
}
