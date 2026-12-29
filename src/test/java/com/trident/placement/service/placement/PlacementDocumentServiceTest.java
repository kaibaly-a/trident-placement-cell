package com.trident.placement.service.placement;

import com.trident.placement.dto.tpo.PlacementDtos.VerifyDocumentRequest;
import com.trident.placement.entity.PlacementOffer;
import com.trident.placement.entity.PlacementOfferDocument;
import com.trident.placement.entity.PlacementOfferDocument.Type;
import com.trident.placement.entity.PlacementOfferDocument.Verification;
import com.trident.placement.enums.JoiningStatus;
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
    void studentIsToldOnceAboutTheLetterAndOnlyWhenTheOfferWasSentToThem() {
        PlacementOfferDocument letter = PlacementOfferDocument.builder().id(5L).documentType(Type.OFFER_LETTER).build();
        when(docs.findByIdAndOfferIdAndDeletedAtIsNull(5L, 1L)).thenReturn(Optional.of(letter));
        service.verify(7L, 5L, new VerifyDocumentRequest("REJECTED", "blurred"), "tpo"); // still RECEIVED
        verify(placements, never()).notifyStudent(any(), any());

        letter.setVerificationStatus(PlacementOfferDocument.Verification.PENDING);
        offer.setOfferStatus(OfferStatus.ACCEPTED);
        service.verify(7L, 5L, new VerifyDocumentRequest("REJECTED", "blurred"), "tpo");
        service.verify(7L, 5L, new VerifyDocumentRequest("REJECTED", "still blurred"), "tpo");
        verify(placements, times(1)).notifyStudent(offer, com.trident.placement.entity.StudentNotification.Type.LETTER_REJECTED);
        service.verify(7L, 5L, new VerifyDocumentRequest("VERIFIED", null), "tpo");
        verify(placements, times(1)).notifyStudent(offer, com.trident.placement.entity.StudentNotification.Type.LETTER_VERIFIED);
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

    private PlacementOfferDocument letter(Verification v) {
        PlacementOfferDocument d = PlacementOfferDocument.builder().id(5L).documentType(Type.OFFER_LETTER).verificationStatus(v)
                .originalFileName("a.pdf").storageKey("students/x/offers/a.pdf").uploadedBy("me").build();
        when(docs.findByIdAndOfferIdAndDeletedAtIsNull(5L, 1L)).thenReturn(Optional.of(d));
        when(docs.findFirstByOfferIdAndDocumentTypeAndDeletedAtIsNull(1L, "OFFER_LETTER")).thenReturn(Optional.of(d));
        return d;
    }

    @Test
    void verifyingTheLetterIsOneStepAndCannotBeRepeated() {
        PlacementOfferDocument d = letter(Verification.PENDING);
        service.verify(7L, 5L, new VerifyDocumentRequest("VERIFIED", null), "tpo");
        assertEquals("tpo", d.getVerifiedBy());
        verify(placements).letterVerificationChanged(offer, d, "tpo");
        assertThrows(ApiException.class, () -> service.verify(7L, 5L, new VerifyDocumentRequest("VERIFIED", null), "other"));
        assertEquals("tpo", d.getVerifiedBy());

        // Record from the old two-step flow: letter verified, accepted offer not marked. One click finishes it.
        offer.setOfferStatus(OfferStatus.ACCEPTED);
        service.verify(7L, 5L, new VerifyDocumentRequest("VERIFIED", null), "tpo2");
        verify(placements).letterVerificationChanged(offer, d, "tpo2");
    }

    @Test
    void verifiedLetterIsLockedForEveryoneUntilUndone() throws IOException {
        PlacementOfferDocument d = letter(Verification.VERIFIED);
        assertThrows(ApiException.class, () -> service.upload(7L, "OFFER_LETTER", PDF, "b.pdf", "tpo"));
        assertThrows(ApiException.class, () -> service.uploadLetterAsStudent(offer, PDF, "b.pdf", "me"));
        assertThrows(ApiException.class, () -> service.delete(7L, 5L, "x", "tpo"));
        assertThrows(ApiException.class, () -> service.verify(7L, 5L, new VerifyDocumentRequest("REJECTED", "x"), "tpo"));
        assertEquals(0, files());

        assertThrows(ApiException.class, () -> service.verify(7L, 5L, new VerifyDocumentRequest("PENDING", " "), "tpo"));
        offer.setJoiningStatus(JoiningStatus.JOINED);
        assertThrows(ApiException.class, () -> service.verify(7L, 5L, new VerifyDocumentRequest("PENDING", "wrong file"), "tpo"));
        offer.setJoiningStatus(JoiningStatus.PENDING);
        service.verify(7L, 5L, new VerifyDocumentRequest("PENDING", "wrong file"), "tpo");
        assertEquals(Verification.PENDING, d.getVerificationStatus());
        assertNull(d.getVerifiedBy());
        verify(audit).change(eq(1L), eq("DOCUMENT_UNVERIFIED"), any(), any(), any(), eq("wrong file"), eq("tpo"));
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
