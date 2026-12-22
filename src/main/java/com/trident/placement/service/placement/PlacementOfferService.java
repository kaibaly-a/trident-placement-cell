package com.trident.placement.service.placement;

import com.trident.placement.dto.tpo.PlacementDtos.*;
import com.trident.placement.entity.Application;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.DriveJD;
import com.trident.placement.entity.PlacementOffer;
import com.trident.placement.entity.PlacementOfferDocument.Type;
import com.trident.placement.entity.PlacementOfferDocument.Verification;
import com.trident.placement.entity.Student;
import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.enums.JoiningStatus;
import com.trident.placement.enums.OfferStatus;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.AdminApplicationRepository;
import com.trident.placement.repository.DriveJDRepository;
import com.trident.placement.repository.PlacementOfferAuditRepository;
import com.trident.placement.repository.PlacementOfferDocumentRepository;
import com.trident.placement.repository.PlacementOfferRepository;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.storage.UploadValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Offer and joining lifecycle of selected applications. All rules are in {@link OfferRules}. */
@Service
@RequiredArgsConstructor
public class PlacementOfferService {

    private final AdminApplicationRepository applications;
    private final StudentRepository students;
    private final DriveJDRepository jobDescriptions;
    private final PlacementOfferRepository offers;
    private final PlacementOfferDocumentRepository documents;
    private final PlacementOfferAuditRepository history;
    private final OfferAudit audit;
    private final UploadValidator uploads;

    /** Policy: a verified offer letter is needed before the offer itself can be verified. */
    @Value("${app.placement.require-verified-offer-letter:true}")
    private boolean requireOfferLetter = true;

    // ── read ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PlacementDetail detail(Long applicationId) {
        Application app = requireSelected(applicationId);
        Drive d = app.getDrive();
        Student s = students.findByRegdno(app.getRegdno()).orElseThrow(() -> ApiException.notFound("Student not found."));
        DriveJD jd = jobDescriptions.findByDriveIdWithSteps(d.getId()).orElse(null);
        PlacementOffer offer = offers.findByApplicationId(applicationId).orElse(null);

        Map<Long, PlacementOffer> byApplication = offers.findByRegdno(app.getRegdno()).stream()
                .collect(Collectors.toMap(PlacementOffer::getApplicationId, Function.identity()));
        List<OtherOffer> others = applications.findByRegdnoWithDrive(app.getRegdno()).stream()
                .filter(a -> a.getStatus() == ApplicationStatus.APPROVED && !a.getId().equals(applicationId))
                .map(a -> other(a, byApplication.get(a.getId())))
                .toList();

        return PlacementDetail.builder()
                .applicationId(applicationId)
                .regdno(s.getRegdno()).name(s.getName()).email(s.getEmail()).phone(s.getPhno())
                .passoutYear(s.getDegreeYop()).branch(s.getBranchCode()).course(s.getCourse())
                .driveId(d.getId()).company(d.getCompanyName()).role(d.getRole())
                .driveType(d.getDriveType() == null ? null : d.getDriveType().name())
                .driveCtc(dbl(d.getLpaPackage()))
                .defaults(OfferDefaults.builder()
                        .employmentType(jd == null ? null : OfferRules.matchEmploymentType(jd.getEmploymentType()).orElse(null))
                        .workLocation(jd == null ? null : jd.getJobLocation())
                        .annualCtc(dbl(d.getLpaPackage()))
                        // The selection time is not stored separately; the last status update is the closest value.
                        .selectionDate(app.getUpdatedAt() == null ? null : app.getUpdatedAt().toLocalDate().toString())
                        .build())
                .offer(offer == null ? null : view(offer))
                .documents(offer == null ? List.of()
                        : documents.findByOfferIdAndDeletedAtIsNullOrderByUploadedAtDesc(offer.getId()).stream()
                        .map(x -> DocumentView.builder()
                                .id(x.getId()).type(x.getDocumentType().name()).fileName(x.getOriginalFileName())
                                .fileSize(x.getFileSize()).verificationStatus(x.getVerificationStatus().name())
                                .verificationNote(x.getVerificationNote()).verifiedAt(str(x.getVerifiedAt()))
                                .verifiedBy(x.getVerifiedBy()).uploadedAt(str(x.getUploadedAt())).uploadedBy(x.getUploadedBy())
                                .build()).toList())
                .history(offer == null ? List.of()
                        : history.findTop200ByOfferIdOrderByCreatedAtDescIdDesc(offer.getId()).stream()
                        .map(h -> AuditView.builder().at(str(h.getCreatedAt())).actor(h.getActor()).action(h.getAction())
                                .field(h.getFieldName()).oldValue(h.getOldValue()).newValue(h.getNewValue())
                                .reason(h.getReason()).build()).toList())
                .otherOffers(others)
                .employmentTypes(OfferRules.EMPLOYMENT_TYPES)
                .maxFileBytes(uploads.maxPdfBytes())
                .offerLetterRequired(requireOfferLetter)
                .build();
    }

    // ── details ──────────────────────────────────────────────────────────────

    /** First save records the offer as RECEIVED; later saves update its details. */
    @Transactional
    public void saveDetails(Long applicationId, OfferDetailsRequest r, String actor) {
        Application app = requireSelected(applicationId);
        String employmentType = OfferRules.employmentType(r.getEmploymentType());
        String location = OfferRules.text(r.getWorkLocation(), "Work location", 255);
        BigDecimal ctc = OfferRules.ctc(r.getAnnualCtc());
        String notes = OfferRules.text(r.getNotes(), "Notes", OfferRules.MAX_NOTES);

        PlacementOffer o = offers.findByApplicationId(applicationId).orElse(null);
        boolean created = o == null;
        if (created) {
            if (r.getVersion() != null) throw stale();
            if (r.getResponseDate() != null) {
                throw ApiException.badRequest("Set the response date when the student accepts or declines.");
            }
            o = PlacementOffer.builder().applicationId(applicationId).regdno(app.getRegdno())
                    .offerStatus(OfferStatus.RECEIVED).createdBy(actor).updatedBy(actor).build();
        } else {
            checkVersion(o, r.getVersion());
        }
        OfferRules.checkDates(r.getSelectionDate(), r.getOfferReleaseDate(), r.getResponseDate(),
                r.getExpectedJoiningDate(), o.getActualJoiningDate(), LocalDate.now());

        if (o.getVerifiedAt() != null && !(sameNumber(o.getAnnualCtc(), ctc)
                && Objects.equals(o.getEmploymentType(), employmentType)
                && Objects.equals(o.getSelectionDate(), r.getSelectionDate())
                && Objects.equals(o.getOfferReleaseDate(), r.getOfferReleaseDate())
                && Objects.equals(o.getResponseDate(), r.getResponseDate()))) {
            throw ApiException.conflict("This offer is verified. Remove the verification before changing its package, "
                    + "employment type or offer dates.");
        }
        if (o.getResponseDate() == null && r.getResponseDate() != null
                && o.getOfferStatus() != OfferStatus.ACCEPTED && o.getOfferStatus() != OfferStatus.DECLINED) {
            throw ApiException.badRequest("Set the response date when the student accepts or declines.");
        }

        PlacementOffer before = copy(o);
        o.setEmploymentType(employmentType);
        o.setWorkLocation(location);
        o.setAnnualCtc(ctc);
        o.setSelectionDate(r.getSelectionDate());
        o.setOfferReleaseDate(r.getOfferReleaseDate());
        o.setResponseDate(r.getResponseDate());
        o.setExpectedJoiningDate(r.getExpectedJoiningDate());
        o.setFollowUpDate(r.getFollowUpDate());
        o.setNotes(notes);
        o = save(o, actor);

        Long id = o.getId();
        if (created) audit.event(id, "OFFER_RECORDED", OfferStatus.RECEIVED.name(), null, actor);
        String action = "DETAILS_UPDATED";
        audit.change(id, action, "employmentType", before.getEmploymentType(), employmentType, null, actor);
        audit.change(id, action, "workLocation", before.getWorkLocation(), location, null, actor);
        if (!sameNumber(before.getAnnualCtc(), ctc)) audit.change(id, action, "annualCtc", before.getAnnualCtc(), ctc, null, actor);
        audit.change(id, action, "selectionDate", before.getSelectionDate(), r.getSelectionDate(), null, actor);
        audit.change(id, action, "offerReleaseDate", before.getOfferReleaseDate(), r.getOfferReleaseDate(), null, actor);
        audit.change(id, action, "responseDate", before.getResponseDate(), r.getResponseDate(), null, actor);
        audit.change(id, action, "expectedJoiningDate", before.getExpectedJoiningDate(), r.getExpectedJoiningDate(), null, actor);
        audit.change(id, action, "followUpDate", before.getFollowUpDate(), r.getFollowUpDate(), null, actor);
        audit.change(id, action, "notes", before.getNotes(), notes, null, actor);
    }

    // ── offer lifecycle ──────────────────────────────────────────────────────

    @Transactional
    public void changeOfferStatus(Long applicationId, StatusRequest r, String actor) {
        changeOfferStatus(applicationId, r, actor, "OFFER_STATUS");
    }

    /** @param action history label, so a student's own answer can be told apart from one entered by the TPO */
    @Transactional
    public void changeOfferStatus(Long applicationId, StatusRequest r, String actor, String action) {
        PlacementOffer o = requireOffer(applicationId);
        checkVersion(o, r.getVersion());
        OfferStatus from = o.getOfferStatus();
        OfferStatus to = parse(OfferStatus.class, r.getStatus(), "offer status");
        if (o.getJoiningStatus() == JoiningStatus.JOINED) {
            throw ApiException.conflict("The student has joined. Change the joining status first.");
        }
        if (!OfferRules.nextOfferStatuses(o).contains(to)) {
            throw ApiException.conflict("An offer cannot move from " + label(from) + " to " + label(to) + ".");
        }
        String reason = reason(r.getReason(), OfferRules.needsReason(from, to));

        if (to == OfferStatus.ACCEPTED) {
            offers.findByRegdnoAndOfferStatus(o.getRegdno(), OfferStatus.ACCEPTED).stream().findFirst().ifPresent(x -> {
                throw alreadyAccepted();
            });
        }

        LocalDate oldResponse = o.getResponseDate();
        if (to == OfferStatus.ACCEPTED || to == OfferStatus.DECLINED) {
            LocalDate date = r.getDate() != null ? r.getDate() : LocalDate.now();
            OfferRules.checkDates(o.getSelectionDate(), o.getOfferReleaseDate(), date, o.getExpectedJoiningDate(), null, LocalDate.now());
            o.setResponseDate(date);
        } else if (to == OfferStatus.PENDING_RESPONSE) {
            o.setResponseDate(null);
        }

        JoiningStatus oldJoining = o.getJoiningStatus();
        LocalDateTime oldVerified = o.getVerifiedAt();
        if (from == OfferStatus.ACCEPTED) { // no longer the final offer
            o.setVerifiedAt(null);
            o.setVerifiedBy(null);
            o.setJoiningStatus(JoiningStatus.PENDING);
        }
        o.setOfferStatus(to);
        o = save(o, actor);

        Long id = o.getId();
        audit.change(id, action, "offerStatus", from, to, reason, actor);
        audit.change(id, action, "responseDate", oldResponse, o.getResponseDate(), reason, actor);
        if (oldVerified != null && o.getVerifiedAt() == null) audit.event(id, "OFFER_UNVERIFIED", null, reason, actor);
        audit.change(id, "JOINING_STATUS", "joiningStatus", oldJoining, o.getJoiningStatus(), reason, actor);
    }

    @Transactional
    public void verifyOffer(Long applicationId, VerifyOfferRequest r, String actor) {
        PlacementOffer o = requireOffer(applicationId);
        checkVersion(o, r.getVersion());
        lock(o);
        if (r.getVerified() == null) throw ApiException.badRequest("Choose whether the offer is verified.");
        if (r.getVerified()) {
            if (o.getOfferStatus() != OfferStatus.ACCEPTED) throw ApiException.conflict("Only an accepted offer can be verified.");
            if (o.getVerifiedAt() != null) throw ApiException.conflict("This offer is already verified.");
            if (requireOfferLetter && !documents.existsByOfferIdAndDocumentTypeAndVerificationStatusAndDeletedAtIsNull(
                    o.getId(), Type.OFFER_LETTER, Verification.VERIFIED)) {
                throw ApiException.conflict("Upload and verify the offer letter before verifying the offer.");
            }
            o.setVerifiedAt(LocalDateTime.now());
            o.setVerifiedBy(actor);
            o = save(o, actor);
            audit.event(o.getId(), "OFFER_VERIFIED", null, OfferRules.text(r.getReason(), "Reason", OfferRules.MAX_REASON), actor);
        } else {
            if (o.getVerifiedAt() == null) throw ApiException.conflict("This offer is not verified.");
            if (o.getJoiningStatus() != JoiningStatus.PENDING) {
                throw ApiException.conflict("Set the joining status back to Pending before removing the verification.");
            }
            String reason = reason(r.getReason(), true);
            o.setVerifiedAt(null);
            o.setVerifiedBy(null);
            o = save(o, actor);
            audit.event(o.getId(), "OFFER_UNVERIFIED", null, reason, actor);
        }
    }

    // ── joining lifecycle ────────────────────────────────────────────────────

    @Transactional
    public void changeJoiningStatus(Long applicationId, StatusRequest r, String actor) {
        PlacementOffer o = requireOffer(applicationId);
        checkVersion(o, r.getVersion());
        JoiningStatus from = o.getJoiningStatus();
        JoiningStatus to = parse(JoiningStatus.class, r.getStatus(), "joining status");
        if (!o.isConfirmed()) {
            throw ApiException.conflict("Joining can be tracked only after the offer is accepted and verified.");
        }
        if (!OfferRules.nextJoiningStatuses(o).contains(to)) {
            throw ApiException.conflict("Joining cannot move from " + label(from) + " to " + label(to) + ".");
        }
        String reason = reason(r.getReason(), OfferRules.needsReason(to));
        LocalDate oldExpected = o.getExpectedJoiningDate();
        LocalDate oldActual = o.getActualJoiningDate();

        switch (to) {
            case JOINED -> {
                if (r.getDate() == null) throw ApiException.badRequest("Enter the actual joining date.");
                OfferRules.checkDates(null, o.getOfferReleaseDate(), null, null, r.getDate(), LocalDate.now());
                o.setActualJoiningDate(r.getDate());
            }
            case DELAYED -> {
                if (r.getDate() == null) throw ApiException.badRequest("Enter the new expected joining date.");
                if (oldExpected != null && !r.getDate().isAfter(oldExpected)) {
                    throw ApiException.badRequest("The new expected joining date must be later than the current one.");
                }
                OfferRules.checkDates(null, o.getOfferReleaseDate(), null, r.getDate(), null, LocalDate.now());
                o.setExpectedJoiningDate(r.getDate());
            }
            default -> o.setActualJoiningDate(null);
        }
        o.setJoiningStatus(to);
        o = save(o, actor);

        Long id = o.getId();
        audit.change(id, "JOINING_STATUS", "joiningStatus", from, to, reason, actor);
        audit.change(id, "JOINING_STATUS", "expectedJoiningDate", oldExpected, o.getExpectedJoiningDate(), reason, actor);
        audit.change(id, "JOINING_STATUS", "actualJoiningDate", oldActual, o.getActualJoiningDate(), reason, actor);
    }

    // ── shared helpers ───────────────────────────────────────────────────────

    /** The application, only while it counts as a placement (status APPROVED). */
    @Transactional(readOnly = true)
    public Application requireSelected(Long applicationId) {
        return applications.findById(applicationId)
                .filter(a -> a.getStatus() == ApplicationStatus.APPROVED)
                .orElseThrow(() -> ApiException.notFound("Placement not found. The student may no longer be marked as selected."));
    }

    @Transactional(readOnly = true)
    public PlacementOffer requireOffer(Long applicationId) {
        requireSelected(applicationId);
        return offers.findByApplicationId(applicationId)
                .orElseThrow(() -> ApiException.conflict("Record the offer details first."));
    }

    /** Call inside a transaction, before reading or changing the offer's documents. */
    void lock(PlacementOffer o) {
        try {
            offers.lockById(o.getId());
        } catch (OptimisticLockingFailureException e) {
            throw stale();
        }
    }

    private PlacementOffer save(PlacementOffer o, String actor) {
        o.setUpdatedBy(actor);
        try {
            return offers.saveAndFlush(o);
        } catch (OptimisticLockingFailureException e) {
            throw stale();
        } catch (DataIntegrityViolationException e) {
            // Another request got there first: second accepted offer, or the offer was just recorded.
            throw o.getOfferStatus() == OfferStatus.ACCEPTED ? alreadyAccepted() : stale();
        }
    }

    private static void checkVersion(PlacementOffer o, Long version) {
        if (!Objects.equals(o.getVersion(), version)) throw stale();
    }

    private static ApiException stale() {
        return ApiException.conflict("Someone else changed this placement. Reload the page and try again.");
    }

    private static ApiException alreadyAccepted() {
        return ApiException.conflict("This student has already accepted another offer. "
                + "Mark that offer as Declined or Withdrawn first.");
    }

    private static String reason(String raw, boolean required) {
        String v = OfferRules.text(raw, "Reason", OfferRules.MAX_REASON);
        if (required && v == null) throw ApiException.badRequest("Enter a reason for this change.");
        return v;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String raw, String what) {
        try {
            return Enum.valueOf(type, raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Unknown " + what + ".");
        }
    }

    private static String label(Enum<?> e) {
        return e.name().charAt(0) + e.name().substring(1).toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static OfferView view(PlacementOffer o) {
        return OfferView.builder()
                .version(o.getVersion())
                .offerStatus(o.getOfferStatus().name()).joiningStatus(o.getJoiningStatus().name())
                .finalOffer(o.getOfferStatus() == OfferStatus.ACCEPTED).confirmed(o.isConfirmed())
                .employmentType(o.getEmploymentType()).workLocation(o.getWorkLocation()).annualCtc(dbl(o.getAnnualCtc()))
                .selectionDate(str(o.getSelectionDate())).offerReleaseDate(str(o.getOfferReleaseDate()))
                .responseDate(str(o.getResponseDate())).expectedJoiningDate(str(o.getExpectedJoiningDate()))
                .actualJoiningDate(str(o.getActualJoiningDate())).followUpDate(str(o.getFollowUpDate()))
                .notes(o.getNotes()).verifiedAt(str(o.getVerifiedAt())).verifiedBy(o.getVerifiedBy())
                .updatedAt(str(o.getUpdatedAt())).updatedBy(o.getUpdatedBy())
                .nextOfferStatuses(OfferRules.nextOfferStatuses(o).stream().sorted()
                        .map(x -> next(x, OfferRules.needsReason(o.getOfferStatus(), x))).toList())
                .nextJoiningStatuses(OfferRules.nextJoiningStatuses(o).stream().sorted()
                        .map(x -> next(x, OfferRules.needsReason(x))).toList())
                .build();
    }

    private static NextStatus next(Enum<?> status, boolean reasonRequired) {
        return NextStatus.builder().status(status.name()).reasonRequired(reasonRequired).build();
    }

    private static OtherOffer other(Application a, PlacementOffer o) {
        BigDecimal ctc = o != null && o.getAnnualCtc() != null ? o.getAnnualCtc() : a.getDrive().getLpaPackage();
        return OtherOffer.builder().applicationId(a.getId()).company(a.getDrive().getCompanyName()).role(a.getDrive().getRole())
                .annualCtc(dbl(ctc)).offerStatus(o == null ? null : o.getOfferStatus().name())
                .finalOffer(o != null && o.getOfferStatus() == OfferStatus.ACCEPTED).build();
    }

    private static PlacementOffer copy(PlacementOffer o) {
        return PlacementOffer.builder().employmentType(o.getEmploymentType()).workLocation(o.getWorkLocation())
                .annualCtc(o.getAnnualCtc()).selectionDate(o.getSelectionDate()).offerReleaseDate(o.getOfferReleaseDate())
                .responseDate(o.getResponseDate()).expectedJoiningDate(o.getExpectedJoiningDate())
                .followUpDate(o.getFollowUpDate()).notes(o.getNotes()).build();
    }

    private static boolean sameNumber(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? a == b : a.compareTo(b) == 0;
    }

    private static Double dbl(BigDecimal v) {
        return v == null ? null : v.doubleValue();
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
