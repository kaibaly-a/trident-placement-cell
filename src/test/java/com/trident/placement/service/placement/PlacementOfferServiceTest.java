package com.trident.placement.service.placement;

import com.trident.placement.dto.tpo.PlacementDtos.*;
import com.trident.placement.entity.*;
import com.trident.placement.entity.PlacementOfferDocument.Verification;
import com.trident.placement.enums.*;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.*;
import com.trident.placement.storage.UploadValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PlacementOfferServiceTest {

    private static final long APP = 7L;
    private static final LocalDate TODAY = LocalDate.now();
    private static final LocalDateTime LETTER_TIME = LocalDateTime.of(2026, 12, 1, 10, 0);

    private final AdminApplicationRepository apps = mock(AdminApplicationRepository.class);
    private final PlacementOfferRepository offers = mock(PlacementOfferRepository.class);
    private final PlacementOfferDocumentRepository docs = mock(PlacementOfferDocumentRepository.class);
    private final PlacementOfferAuditRepository auditRepo = mock(PlacementOfferAuditRepository.class);
    private final List<PlacementOfferAudit> audit = new ArrayList<>();
    private Application app;
    private PlacementOfferService service;
    private final com.trident.placement.service.student.StudentNotificationService notifications = mock(com.trident.placement.service.student.StudentNotificationService.class);

    @BeforeEach
    void setUp() {
        app = Application.builder().id(APP).regdno("R1").status(ApplicationStatus.APPROVED).drive(new Drive()).build();
        when(apps.findById(APP)).thenReturn(Optional.of(app));
        when(offers.saveAndFlush(any())).thenAnswer(i -> {
            PlacementOffer o = i.getArgument(0);
            if (o.getId() == null) o.setId(1L);
            return o;
        });
        when(auditRepo.save(any())).thenAnswer(i -> {
            audit.add(i.getArgument(0));
            return i.getArgument(0);
        });
        service = new PlacementOfferService(apps, mock(StudentRepository.class), mock(DriveJDRepository.class), offers, docs,
                auditRepo, new OfferAudit(auditRepo), new UploadValidator(DataSize.ofMegabytes(1), DataSize.ofMegabytes(1)), notifications);
    }

    private PlacementOffer given(OfferStatus status, boolean verified, JoiningStatus joining) {
        PlacementOffer o = PlacementOffer.builder().id(1L).applicationId(APP).regdno("R1").offerStatus(status)
                .joiningStatus(joining).verifiedAt(verified ? LocalDateTime.now() : null).version(3L).build();
        when(offers.findByApplicationId(APP)).thenReturn(Optional.of(o));
        return o;
    }

    private static StatusRequest to(String status, LocalDate date, String reason) {
        return new StatusRequest(3L, status, date, reason);
    }

    private static void fails(HttpStatus status, Executable e) {
        assertEquals(status, assertThrows(ApiException.class, e).getStatus());
    }

    private boolean audited(String action, String newValue) {
        return audit.stream().anyMatch(a -> a.getAction().equals(action) && java.util.Objects.equals(a.getNewValue(), newValue));
    }

    @Test
    void onlySelectedApplicationsCanHaveAnOffer() {
        app.setStatus(ApplicationStatus.SHORTLISTED);
        fails(HttpStatus.NOT_FOUND, () -> service.saveDetails(APP, new OfferDetailsRequest(), "tpo"));
        verify(offers, never()).saveAndFlush(any());
    }

    @Test
    void firstSaveRecordsTheOfferAsReceivedAndAuditsIt() {
        service.saveDetails(APP, OfferDetailsRequest.builder().employmentType("full-time").annualCtc(new BigDecimal("6.5")).build(), "tpo");
        verify(offers).saveAndFlush(argThat(o -> o.getOfferStatus() == OfferStatus.RECEIVED
                && "Full Time".equals(o.getEmploymentType()) && "tpo".equals(o.getCreatedBy())));
        assertTrue(audited("OFFER_RECORDED", "RECEIVED"));
        assertTrue(audited("DETAILS_UPDATED", "6.50"));
    }

    @Test
    void studentIsToldWhenAnOfferIsSentReopenedOrWithdrawnButNotAboutTheirOwnAnswer() {
        java.util.function.Function<String, com.trident.placement.entity.StudentNotification.Type> type = com.trident.placement.entity.StudentNotification.Type::valueOf;
        given(OfferStatus.RECEIVED, false, JoiningStatus.PENDING);
        service.changeOfferStatus(APP, to("PENDING_RESPONSE", null, null), "tpo");
        verify(notifications).send("R1", type.apply("OFFER_SENT"), app.getDrive());
        service.recordStudentDecision(APP, 3L, false, "other plans", "student");
        verifyNoMoreInteractions(notifications);
        service.changeOfferStatus(APP, to("PENDING_RESPONSE", null, "asked again"), "tpo");
        verify(notifications).send("R1", type.apply("OFFER_REOPENED"), app.getDrive());
        service.changeOfferStatus(APP, to("WITHDRAWN", null, "company"), "tpo");
        verify(notifications).send("R1", type.apply("OFFER_WITHDRAWN"), app.getDrive());
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void staleVersionIsRefused() {
        given(OfferStatus.RECEIVED, false, JoiningStatus.PENDING);
        fails(HttpStatus.CONFLICT, () -> service.changeOfferStatus(APP, new StatusRequest(2L, "WITHDRAWN", null, "x"), "tpo"));
    }

    @Test
    void staffCannotDecideForTheStudent() {
        for (OfferStatus from : OfferStatus.values()) {
            PlacementOffer o = given(from, false, JoiningStatus.PENDING);
            for (String to : List.of("ACCEPTED", "DECLINED")) {
                fails(HttpStatus.FORBIDDEN, () -> service.changeOfferStatus(APP, to(to, TODAY, "on their behalf"), "tpo"));
            }
            assertTrue(OfferRules.nextStaffStatuses(o).stream().noneMatch(OfferRules::isStudentDecision));
            assertEquals(from, o.getOfferStatus());
        }
        assertTrue(audit.isEmpty());
    }

    @Test
    void staffCanReopenAnAnswerWithAReasonButNotChangeIt() {
        PlacementOffer o = given(OfferStatus.DECLINED, false, JoiningStatus.PENDING);
        o.setResponseDate(TODAY);
        fails(HttpStatus.BAD_REQUEST, () -> service.changeOfferStatus(APP, to("PENDING_RESPONSE", null, " "), "tpo"));
        service.changeOfferStatus(APP, to("PENDING_RESPONSE", null, "Clicked by mistake"), "tpo");
        assertNull(o.getResponseDate());
        assertTrue(audited("OFFER_STATUS", "PENDING_RESPONSE"));
    }

    @Test
    void secondAcceptedOfferIsRefusedByCheckAndByDatabase() {
        given(OfferStatus.PENDING_RESPONSE, false, JoiningStatus.PENDING);
        when(offers.findByRegdnoAndOfferStatus("R1", OfferStatus.ACCEPTED)).thenReturn(List.of(new PlacementOffer()));
        fails(HttpStatus.CONFLICT, () -> service.recordStudentDecision(APP, 3L, true, null, "me"));

        when(offers.findByRegdnoAndOfferStatus("R1", OfferStatus.ACCEPTED)).thenReturn(List.of());
        doThrow(new DataIntegrityViolationException("UX_PO_ONE_ACCEPTED")).when(offers).saveAndFlush(any());
        ApiException e = assertThrows(ApiException.class, () -> service.recordStudentDecision(APP, 3L, true, null, "me"));
        assertTrue(e.getMessage().contains("already been accepted"));
        assertTrue(audit.isEmpty());
    }

    private void letter(Verification v) {
        when(docs.findFirstByOfferIdAndDocumentTypeAndDeletedAtIsNull(1L, "OFFER_LETTER")).thenReturn(Optional.of(
                PlacementOfferDocument.builder().id(5L).verificationStatus(v)
                        .verifiedAt(v == Verification.VERIFIED ? LETTER_TIME : null).verifiedBy(v == Verification.VERIFIED ? "tpo" : null).build()));
    }

    @Test
    void acceptingDoesNotVerifyAndUsesAnExistingVerification() {
        PlacementOffer o = given(OfferStatus.PENDING_RESPONSE, false, JoiningStatus.PENDING);
        letter(Verification.PENDING);
        service.recordStudentDecision(APP, 3L, true, null, "me");
        assertEquals(TODAY, o.getResponseDate());
        assertFalse(o.isConfirmed());

        o = given(OfferStatus.PENDING_RESPONSE, false, JoiningStatus.PENDING);
        letter(Verification.VERIFIED);
        service.recordStudentDecision(APP, 3L, true, null, "me");
        assertEquals(LETTER_TIME, o.getVerifiedAt());
        assertEquals("tpo", o.getVerifiedBy());

        o = given(OfferStatus.PENDING_RESPONSE, false, JoiningStatus.PENDING);
        service.recordStudentDecision(APP, 3L, false, "Higher studies", "me");
        assertEquals(OfferStatus.DECLINED, o.getOfferStatus());
        assertNull(o.getVerifiedAt());
    }

    @Test
    void decisionSaysWhetherTheStudentMadeIt() {
        PlacementOffer o = given(OfferStatus.PENDING_RESPONSE, false, JoiningStatus.PENDING);
        assertTrue(service.decision(o).isEmpty());
        o.setOfferStatus(OfferStatus.ACCEPTED);
        for (String action : List.of("STUDENT_RESPONSE", "OFFER_STATUS")) {
            when(auditRepo.findLatestStatusChange(1L, "ACCEPTED")).thenReturn(Optional.of(
                    PlacementOfferAudit.builder().action(action).actor("someone").createdAt(LETTER_TIME).build()));
            OfferDecision d = service.decision(o).orElseThrow();
            assertEquals(action.equals("STUDENT_RESPONSE"), d.isByStudent());
            assertEquals("someone", d.getBy());
        }
    }

    @Test
    void leavingAcceptedClearsVerificationAndJoining() {
        PlacementOffer o = given(OfferStatus.ACCEPTED, true, JoiningStatus.DELAYED);
        service.changeOfferStatus(APP, to("WITHDRAWN", null, "Company cancelled"), "tpo");
        assertNull(o.getVerifiedAt());
        assertEquals(JoiningStatus.PENDING, o.getJoiningStatus());
    }

    @Test
    void joinedStudentsOfferIsLocked() {
        given(OfferStatus.ACCEPTED, true, JoiningStatus.JOINED);
        fails(HttpStatus.CONFLICT, () -> service.changeOfferStatus(APP, to("WITHDRAWN", null, "x"), "tpo"));
    }

    @Test
    void joiningNeedsAConfirmedOfferAndValidDates() {
        given(OfferStatus.ACCEPTED, false, JoiningStatus.PENDING);
        fails(HttpStatus.CONFLICT, () -> service.changeJoiningStatus(APP, to("JOINED", TODAY, null), "tpo"));

        PlacementOffer o = given(OfferStatus.ACCEPTED, true, JoiningStatus.PENDING);
        fails(HttpStatus.BAD_REQUEST, () -> service.changeJoiningStatus(APP, to("JOINED", null, null), "tpo"));
        fails(HttpStatus.BAD_REQUEST, () -> service.changeJoiningStatus(APP, to("JOINED", TODAY.plusDays(1), null), "tpo"));
        fails(HttpStatus.BAD_REQUEST, () -> service.changeJoiningStatus(APP, to("DELAYED", null, "late"), "tpo"));
        service.changeJoiningStatus(APP, to("JOINED", TODAY, null), "tpo");
        assertEquals(JoiningStatus.JOINED, o.getJoiningStatus());
        assertEquals(TODAY, o.getActualJoiningDate());
    }

    @Test
    void verifiedPackageIsLockedButNotesAreNot() {
        PlacementOffer o = given(OfferStatus.ACCEPTED, true, JoiningStatus.PENDING);
        o.setAnnualCtc(new BigDecimal("6.50"));
        fails(HttpStatus.CONFLICT, () -> service.saveDetails(APP,
                OfferDetailsRequest.builder().version(3L).annualCtc(new BigDecimal("9")).build(), "tpo"));
        service.saveDetails(APP, OfferDetailsRequest.builder().version(3L).annualCtc(new BigDecimal("6.5")).notes("Called HR").build(), "tpo");
        assertEquals("Called HR", o.getNotes());
        assertEquals(1, audit.size());
    }

    @Test
    void impossibleDatesAndPackagesAreRefused() {
        fails(HttpStatus.BAD_REQUEST, () -> service.saveDetails(APP, OfferDetailsRequest.builder()
                .selectionDate(TODAY).offerReleaseDate(TODAY.minusDays(1)).build(), "tpo"));
        fails(HttpStatus.BAD_REQUEST, () -> service.saveDetails(APP, OfferDetailsRequest.builder().annualCtc(BigDecimal.ZERO).build(), "tpo"));
        fails(HttpStatus.BAD_REQUEST, () -> service.saveDetails(APP, OfferDetailsRequest.builder().annualCtc(new BigDecimal("1.234")).build(), "tpo"));
        fails(HttpStatus.BAD_REQUEST, () -> service.saveDetails(APP, OfferDetailsRequest.builder().employmentType("Volunteer").build(), "tpo"));
    }

    @Test
    void selectionCannotBeUndoneWhileAnOfferIsLive() {
        OfferGuard guard = new OfferGuard(offers);
        given(OfferStatus.ACCEPTED, true, JoiningStatus.PENDING);
        assertThrows(IllegalStateException.class, () -> guard.beforeStatusChange(APP, ApplicationStatus.APPROVED, ApplicationStatus.REJECTED));
        assertDoesNotThrow(() -> guard.beforeStatusChange(APP, ApplicationStatus.APPROVED, ApplicationStatus.APPROVED));
        given(OfferStatus.WITHDRAWN, false, JoiningStatus.PENDING);
        assertDoesNotThrow(() -> guard.beforeStatusChange(APP, ApplicationStatus.APPROVED, ApplicationStatus.SHORTLISTED));
    }
}
