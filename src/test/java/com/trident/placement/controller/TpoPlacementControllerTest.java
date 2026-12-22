package com.trident.placement.controller;

import com.trident.placement.dto.tpo.PlacementDtos.PlacementPage;
import com.trident.placement.exception.GlobalExceptionHandler;
import com.trident.placement.service.placement.CurrentStaff;
import com.trident.placement.service.placement.PlacementDocumentService;
import com.trident.placement.service.placement.PlacementOfferService;
import com.trident.placement.service.placement.PlacementQueryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Every endpoint must refuse callers who are not placement staff, because global security is permitAll. */
class TpoPlacementControllerTest {

    private final PlacementQueryService query = mock(PlacementQueryService.class);
    private final PlacementOfferService offers = mock(PlacementOfferService.class);
    private final PlacementDocumentService documents = mock(PlacementDocumentService.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new TpoPlacementController(new CurrentStaff(), query, offers, documents))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "user@example.edu", null, List.of(new SimpleGrantedAuthority(role))));
    }

    @ParameterizedTest
    @CsvSource({"GET,''", "GET,/export", "GET,/7", "PUT,/7", "POST,/7/offer-status", "POST,/7/verification",
            "POST,/7/joining-status", "GET,/7/documents/1/download", "POST,/7/documents/1/verification",
            "DELETE,/7/documents/1"})
    void anonymousAndStudentsAreRefusedEverywhere(String method, String path) throws Exception {
        String url = "/api/tpo/placements" + path;
        mvc.perform(request(HttpMethod.valueOf(method), url).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        signIn("ROLE_STUDENT");
        mvc.perform(request(HttpMethod.valueOf(method), url).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(query, offers, documents);
    }

    @Test
    void uploadIsRefusedForStudents() throws Exception {
        signIn("ROLE_STUDENT");
        mvc.perform(multipart("/api/tpo/placements/7/documents")
                .file(new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[]{1})).param("type", "OFFER_LETTER"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(documents);
    }

    @Test
    void staffCanUseTheApiAndAreNamedAsActor() throws Exception {
        when(query.list(any())).thenReturn(PlacementPage.builder().build());
        for (String role : List.of("ROLE_TPO", "ROLE_ADMIN")) {
            signIn(role);
            mvc.perform(get("/api/tpo/placements").param("view", "CONFIRMED")).andExpect(status().isOk());
        }
        mvc.perform(put("/api/tpo/placements/7").contentType(MediaType.APPLICATION_JSON)
                .content("{\"annualCtc\":6.5,\"selectionDate\":\"2026-12-01\"}")).andExpect(status().isOk());
        verify(offers).saveDetails(eq(7L), argThat(r -> r.getSelectionDate().toString().equals("2026-12-01")), eq("user@example.edu"));
    }
}
