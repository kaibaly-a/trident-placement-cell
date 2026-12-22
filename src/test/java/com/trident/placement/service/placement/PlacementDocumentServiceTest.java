package com.trident.placement.service.placement;

import com.trident.placement.dto.tpo.PlacementDtos.VerifyDocumentRequest;
import com.trident.placement.entity.PlacementOffer;
import com.trident.placement.entity.PlacementOfferDocument;
import com.trident.placement.entity.PlacementOfferDocument.Type;
import com.trident.placement.enums.OfferStatus;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.PlacementOfferDocumentRepository;
import com.trident.placement.storage.LocalFileStorageService;
import com.trident.placement.storage.UploadValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PlacementDocumentServiceTest {

    private static final byte[] PDF = "%PDF-1.4\ntrailer << >>\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);

    @TempDir
    Path tmp;

    private final PlacementOfferService placements = mock(PlacementOfferService.class);
    private final PlacementOfferDocumentRepository docs = mock(PlacementOfferDocumentRepository.class);
    private final OfferAudit audit = mock(OfferAudit.class);
    private PlacementOffer offer;
    private LocalFileStorageService storage;
    private PlacementDocumentService service;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        offer = PlacementOffer.builder().id(1L).regdno("2101289370").offerStatus(OfferStatus.RECEIVED).build();
        when(placements.requireOffer(7L)).thenReturn(offer);
        storage = new LocalFileStorageService(tmp.toString());
        service = new PlacementDocumentService(placements, docs, audit, storage,
                new UploadValidator(DataSize.ofMegabytes(1), DataSize.ofMegabytes(1)), tm, true);
    }

    private long files() throws IOException {
        try (Stream<Path> s = Files.walk(tmp)) {
            return s.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void uploadStoresPrivatelyAndAudits() throws IOException {
        service.upload(7L, "OFFER_LETTER", PDF, "../../offer.pdf", "tpo");
        verify(docs).saveAndFlush(argThat(d -> d.getStorageKey().startsWith("students/2101289370/offers/")
                && d.getOriginalFileName().equals("offer.pdf") && d.getUploadedBy().equals("tpo")));
        verify(audit).change(eq(1L), eq("DOCUMENT_UPLOADED"), anyString(), any(), any(), any(), eq("tpo"));
        assertEquals(1, files());
    }

    @Test
    void databaseFailureLeavesNoFile() throws IOException {
        when(docs.saveAndFlush(any())).thenThrow(new RuntimeException("db"));
        assertThrows(ApiException.class, () -> service.upload(7L, "OFFER_LETTER", PDF, "a.pdf", "tpo"));
        assertEquals(0, files());
    }

    @Test
    void rejectsWrongContentAndEarlyJoiningConfirmation() throws IOException {
        assertThrows(ApiException.class, () -> service.upload(7L, "OFFER_LETTER", "hello".getBytes(), "a.pdf", "tpo"));
        assertThrows(ApiException.class, () -> service.upload(7L, "JOINING_CONFIRMATION", PDF, "a.pdf", "tpo"));
        assertEquals(0, files());
    }

    @Test
    void letterOfAVerifiedOfferCannotChange() {
        offer.setVerifiedAt(LocalDateTime.now());
        when(docs.findByIdAndOfferIdAndDeletedAtIsNull(5L, 1L)).thenReturn(Optional.of(
                PlacementOfferDocument.builder().id(5L).documentType(Type.OFFER_LETTER).storageKey("students/x/offers/a.pdf").build()));
        assertThrows(ApiException.class, () -> service.upload(7L, "OFFER_LETTER", PDF, "a.pdf", "tpo"));
        assertThrows(ApiException.class, () -> service.delete(7L, 5L, "wrong file", "tpo"));
        assertThrows(ApiException.class, () -> service.verify(7L, 5L, new VerifyDocumentRequest("REJECTED", "blurred"), "tpo"));
        verify(docs, never()).saveAndFlush(any());
    }

    @Test
    void documentOfAnotherOfferIsNotFoundAndUnrecordedAccessIsRefused() throws IOException {
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ApiException.class, () -> service.open(7L, 99L, true, "tpo")).getStatus());

        storage.store("students/x/offers/a.pdf", PDF);
        when(docs.findByIdAndOfferIdAndDeletedAtIsNull(5L, 1L)).thenReturn(Optional.of(
                PlacementOfferDocument.builder().id(5L).documentType(Type.OFFER_LETTER).storageKey("students/x/offers/a.pdf").build()));
        doThrow(new RuntimeException("audit down")).when(audit).change(any(), eq("DOCUMENT_VIEWED"), any(), any(), any(), any(), any());
        assertThrows(RuntimeException.class, () -> service.open(7L, 5L, true, "tpo"));
    }
}
