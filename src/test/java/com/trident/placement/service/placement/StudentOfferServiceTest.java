package com.trident.placement.service.placement;

import com.trident.placement.dto.student.StudentOfferDtos.*;
import com.trident.placement.entity.*;
import com.trident.placement.entity.PlacementOfferDocument.Type;
import com.trident.placement.entity.PlacementOfferDocument.Verification;
import com.trident.placement.enums.*;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.*;
import com.trident.placement.storage.LocalFileStorageService;
import com.trident.placement.storage.UploadValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.util.unit.DataSize;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class StudentOfferServiceTest {

    private static final long APP = 7L;
    private static final String ME = "me@example.edu";
    private static final byte[] PDF = "%PDF-1.4\ntrailer << >>\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);

    @TempDir
    Path tmp;

    private final AdminApplicationRepository apps = mock(AdminApplicationRepository.class);
    private final PlacementOfferRepository offers = mock(PlacementOfferRepository.class);
    private final PlacementOfferDocumentRepository docs = mock(PlacementOfferDocumentRepository.class);
    private final PlacementOfferAuditRepository auditRepo = mock(PlacementOfferAuditRepository.class);
    private final List<PlacementOfferAudit> audit = new ArrayList<>();
    private StudentOfferService service;

    @BeforeEach
    void setUp() {
        Application app = Application.builder().id(APP).regdno("R1").status(ApplicationStatus.APPROVED).drive(new Drive()).build();
        when(apps.findById(APP)).thenReturn(Optional.of(app));
        when(apps.findByRegdnoWithDrive("R1")).thenReturn(List.of(app));
        when(offers.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(auditRepo.save(any())).thenAnswer(i -> {
            audit.add(i.getArgument(0));
            return i.getArgument(0);
        });
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        UploadValidator validator = new UploadValidator(DataSize.ofMegabytes(1), DataSize.ofMegabytes(1));
        OfferAudit offerAudit = new OfferAudit(auditRepo);
        PlacementOfferService placements = new PlacementOfferService(apps, mock(StudentRepository.class), mock(DriveJDRepository.class),
                offers, docs, auditRepo, offerAudit, validator, mock(com.trident.placement.service.student.StudentNotificationService.class));
        service = new StudentOfferService(apps, offers, docs, placements, new PlacementDocumentService(placements, docs, offerAudit,
                new LocalFileStorageService(tmp.toString()), validator, tm, true), validator);
    }

    private PlacementOffer given(OfferStatus status) {
        PlacementOffer o = PlacementOffer.builder().id(1L).applicationId(APP).regdno("R1").offerStatus(status)
                .notes("internal").version(3L).build();
        when(offers.findByApplicationId(APP)).thenReturn(Optional.of(o));
        return o;
    }

    private void givenLetter(String uploadedBy, Verification v) {
        when(docs.findFirstByOfferIdAndDocumentTypeAndDeletedAtIsNull(1L, Type.OFFER_LETTER.name())).thenReturn(Optional.of(
                PlacementOfferDocument.builder().id(5L).documentType(Type.OFFER_LETTER).originalFileName("a.pdf").fileSize(1L)
                        .storageKey("students/R1/offers/old.pdf").uploadedBy(uploadedBy).verificationStatus(v).verificationNote("blurred").build()));
    }

    private static void fails(HttpStatus status, Executable e) {
        assertEquals(status, assertThrows(ApiException.class, e).getStatus());
    }

    private StudentOffer mine() {
        return service.list("R1", ME).getOffers().get(0);
    }

    private long files() throws Exception {
        try (Stream<Path> s = Files.walk(tmp)) {
            return s.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void anotherStudentsOfferIsNotFound() {
        given(OfferStatus.PENDING_RESPONSE);
        fails(HttpStatus.NOT_FOUND, () -> service.respond("R2", APP, new OfferResponseRequest(3L, true, null), "x"));
        fails(HttpStatus.NOT_FOUND, () -> service.uploadLetter("R2", APP, PDF, "a.pdf", "x"));
        fails(HttpStatus.NOT_FOUND, () -> service.openLetter("R2", APP, true, "x"));
        verify(offers, never()).saveAndFlush(any());
        verify(docs, never()).saveAndFlush(any());
    }

    @Test
    void unreleasedOfferShowsNoDetailsAndCannotBeAnswered() {
        given(OfferStatus.RECEIVED).setWorkLocation("Secret City");
        assertEquals("PREPARING", mine().getStatus());
        assertNull(mine().getWorkLocation());
        fails(HttpStatus.CONFLICT, () -> service.respond("R1", APP, new OfferResponseRequest(3L, true, null), ME));
        fails(HttpStatus.CONFLICT, () -> service.uploadLetter("R1", APP, PDF, "a.pdf", ME));
        fails(HttpStatus.NOT_FOUND, () -> service.openLetter("R1", APP, true, ME));
    }

    @Test
    void acceptingRecordsTodayAndTheStudentAsActorButDoesNotVerify() {
        PlacementOffer o = given(OfferStatus.PENDING_RESPONSE);
        assertTrue(mine().isCanRespond());
        service.respond("R1", APP, new OfferResponseRequest(3L, true, null), ME);
        assertEquals(OfferStatus.ACCEPTED, o.getOfferStatus());
        assertEquals(LocalDate.now(), o.getResponseDate());
        assertNull(o.getVerifiedAt());
        assertTrue(audit.stream().allMatch(a -> a.getAction().equals("STUDENT_RESPONSE") && a.getActor().equals(ME)));
        assertFalse(mine().isCanRespond());
        fails(HttpStatus.CONFLICT, () -> service.respond("R1", APP, new OfferResponseRequest(3L, false, "changed mind"), ME));
    }

    @Test
    void declineNeedsReasonStaleAndSecondAcceptAreRefused() {
        given(OfferStatus.PENDING_RESPONSE);
        fails(HttpStatus.BAD_REQUEST, () -> service.respond("R1", APP, new OfferResponseRequest(3L, false, " "), ME));
        fails(HttpStatus.BAD_REQUEST, () -> service.respond("R1", APP, new OfferResponseRequest(3L, null, null), ME));
        fails(HttpStatus.CONFLICT, () -> service.respond("R1", APP, new OfferResponseRequest(2L, true, null), ME));
        when(offers.findByRegdnoAndOfferStatus("R1", OfferStatus.ACCEPTED)).thenReturn(List.of(new PlacementOffer()));
        fails(HttpStatus.CONFLICT, () -> service.respond("R1", APP, new OfferResponseRequest(3L, true, null), ME));
        assertTrue(audit.isEmpty());
    }

    @Test
    void letterUploadStartsUnverified() throws Exception {
        given(OfferStatus.ACCEPTED);
        service.uploadLetter("R1", APP, PDF, "../x.pdf", ME);
        verify(docs).saveAndFlush(argThat(d -> d.getVerificationStatus() == Verification.PENDING && d.getUploadedBy().equals(ME)
                && d.getDocumentType() == Type.OFFER_LETTER));
        assertEquals("STUDENT_UPLOAD", audit.get(0).getAction());
        assertEquals(1, files());
    }

    @Test
    void studentCanReplaceOwnOrRejectedLetterOnly() throws Exception {
        PlacementOffer o = given(OfferStatus.ACCEPTED);
        for (Object[] c : new Object[][]{{"tpo@example.edu", Verification.PENDING, false}, {ME, Verification.VERIFIED, false},
                {ME, Verification.PENDING, true}, {"tpo@example.edu", Verification.REJECTED, true}}) {
            givenLetter((String) c[0], (Verification) c[1]);
            assertEquals(c[2], mine().isCanUploadLetter(), c[0] + " " + c[1]);
        }
        givenLetter("tpo@example.edu", Verification.PENDING);
        fails(HttpStatus.CONFLICT, () -> service.uploadLetter("R1", APP, PDF, "a.pdf", ME));
        assertEquals(0, files());
        verify(docs, never()).saveAndFlush(any());

        o.setVerifiedAt(LocalDateTime.now());
        givenLetter(ME, Verification.PENDING);
        assertFalse(mine().isCanUploadLetter());
        fails(HttpStatus.CONFLICT, () -> service.uploadLetter("R1", APP, PDF, "a.pdf", ME));
    }

    @Test
    void letterComesAfterAcceptingAndDecidedByIsShown() throws Exception {
        given(OfferStatus.PENDING_RESPONSE);
        assertFalse(mine().isCanUploadLetter());
        assertNull(mine().getDecidedAt());
        fails(HttpStatus.CONFLICT, () -> service.uploadLetter("R1", APP, PDF, "a.pdf", ME));
        assertEquals(0, files());

        given(OfferStatus.ACCEPTED);
        assertTrue(mine().isCanUploadLetter());
        when(auditRepo.findLatestStatusChange(1L, "ACCEPTED")).thenReturn(Optional.of(PlacementOfferAudit.builder()
                .action("OFFER_STATUS").actor("tpo@example.edu").createdAt(LocalDateTime.now()).build()));
        assertNotNull(mine().getDecidedAt());
        assertFalse(mine().isDecidedByMe());
    }
}
