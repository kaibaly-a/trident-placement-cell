package com.trident.placement.service.placement;

import com.trident.placement.dto.tpo.PlacementDtos.*;
import com.trident.placement.entity.*;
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

    private final AdminApplicationRepository apps = mock(AdminApplicationRepository.class);
    private final PlacementOfferRepository offers = mock(PlacementOfferRepository.class);
    private final PlacementOfferDocumentRepository docs = mock(PlacementOfferDocumentRepository.class);
    private final PlacementOfferAuditRepository auditRepo = mock(PlacementOfferAuditRepository.class);
    private final List<PlacementOfferAudit> audit = new ArrayList<>();
    private Application app;
    private PlacementOfferService service;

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
                auditRepo, new OfferAudit(auditRepo), new UploadValidator(DataSize.ofMegabytes(1), DataSize.ofMegabytes(1)));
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
    void staleVersionIsRefused() {
        given(OfferStatus.RECEIVED, false, JoiningStatus.PENDING);
        fails(HttpStatus.CONFLICT, () -> service.changeOfferStatus(APP, new StatusRequest(2L, "ACCEPTED", null, null), "tpo"));
    }

    @Test
    void secondAcceptedOfferIsRefusedByCheckAndByDatabase() {
        given(OfferStatus.RECEIVED, false, JoiningStatus.PENDING);
        when(offers.findByRegdnoAndOfferStatus("R1", OfferStatus.ACCEPTED)).thenReturn(List.of(new PlacementOffer()));
        fails(HttpStatus.CONFLICT, () -> service.changeOfferStatus(APP, to("ACCEPTED", null, null), "tpo"));

        given(OfferStatus.RECEIVED, false, JoiningStatus.PENDING);
        when(offers.findByRegdnoAndOfferStatus("R1", OfferStatus.ACCEPTED)).thenReturn(List.of());
        doThrow(new DataIntegrityViolationException("UX_PO_ONE_ACCEPTED")).when(offers).saveAndFlush(any());
        ApiException e = assertThrows(ApiException.class, () -> service.changeOfferStatus(APP, to("ACCEPTED", null, null), "tpo"));
        assertTrue(e.getMessage().contains("already accepted"));
        assertTrue(audit.isEmpty());
    }

    @Test
    void acceptingSetsResponseDateAndDecliningNeedsAReason() {
        PlacementOffer o = given(OfferStatus.PENDING_RESPONSE, false, JoiningStatus.PENDING);
        fails(HttpStatus.BAD_REQUEST, () -> service.changeOfferStatus(APP, to("DECLINED", null, " "), "tpo"));
        service.changeOfferStatus(APP, to("ACCEPTED", null, null), "tpo");
        assertEquals(TODAY, o.getResponseDate());
        assertTrue(audited("OFFER_STATUS", "ACCEPTED"));
    }

    @Test
    void leavingAcceptedClearsVerificationAndJoining() {
        PlacementOffer o = given(OfferStatus.ACCEPTED, true, JoiningStatus.DELAYED);
        service.changeOfferStatus(APP, to("WITHDRAWN", null, "Company cancelled"), "tpo");
        assertNull(o.getVerifiedAt());
        assertEquals(JoiningStatus.PENDING, o.getJoiningStatus());
        assertTrue(audited("OFFER_UNVERIFIED", null));
    }

    @Test
    void joinedStudentsOfferIsLocked() {
        given(OfferStatus.ACCEPTED, true, JoiningStatus.JOINED);
        fails(HttpStatus.CONFLICT, () -> service.changeOfferStatus(APP, to("WITHDRAWN", null, "x"), "tpo"));
        fails(HttpStatus.CONFLICT, () -> service.verifyOffer(APP, new VerifyOfferRequest(3L, false, "x"), "tpo"));
    }

    @Test
    void verificationNeedsAcceptedOfferAndVerifiedLetter() {
        given(OfferStatus.RECEIVED, false, JoiningStatus.PENDING);
        fails(HttpStatus.CONFLICT, () -> service.verifyOffer(APP, new VerifyOfferRequest(3L, true, null), "tpo"));

        PlacementOffer o = given(OfferStatus.ACCEPTED, false, JoiningStatus.PENDING);
        fails(HttpStatus.CONFLICT, () -> service.verifyOffer(APP, new VerifyOfferRequest(3L, true, null), "tpo"));

        when(docs.existsByOfferIdAndDocumentTypeAndVerificationStatusAndDeletedAtIsNull(eq(1L), any(), any())).thenReturn(true);
        service.verifyOffer(APP, new VerifyOfferRequest(3L, true, null), "tpo");
        assertTrue(o.isConfirmed());
        assertEquals("tpo", o.getVerifiedBy());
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
