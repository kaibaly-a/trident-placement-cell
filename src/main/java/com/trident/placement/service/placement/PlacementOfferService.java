package com.trident.placement.service.placement;

import com.trident.placement.dto.tpo.PlacementDtos.*;
import com.trident.placement.entity.Application;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.DriveJD;
import com.trident.placement.entity.PlacementOffer;
import com.trident.placement.entity.PlacementOfferDocument;
import com.trident.placement.entity.PlacementOfferDocument.Type;
import com.trident.placement.entity.PlacementOfferDocument.Verification;
import com.trident.placement.entity.Student;
import com.trident.placement.entity.StudentNotification;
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
import com.trident.placement.service.student.StudentNotificationService;
import com.trident.placement.storage.UploadValidator;
import lombok.RequiredArgsConstructor;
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
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Offer and joining lifecycle of selected applications. All rules are in {@link OfferRules}. */
@Service
@RequiredArgsConstructor
public class PlacementOfferService {

    /** History label that tells the student's own answer apart from anything entered by staff. */
    private static final String STUDENT_RESPONSE = "STUDENT_RESPONSE";

    private final AdminApplicationRepository applications;
    private final StudentRepository students;
    private final DriveJDRepository jobDescriptions;
    private final PlacementOfferRepository offers;
    private final PlacementOfferDocumentRepository documents;
    private final PlacementOfferAuditRepository history;
    private final OfferAudit audit;
    private final UploadValidator uploads;
    private final StudentNotificationService notifications;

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
                .offer(offer == null ? null : view(offer, decision(offer).orElse(null)))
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
            o = PlacementOffer.builder().applicationId(applicationId).regdno(app.getRegdno())
                    .offerStatus(OfferStatus.RECEIVED).createdBy(actor).updatedBy(actor).build();
        } else {
            checkVersion(o, r.getVersion());
        }
        OfferRules.checkDates(r.getSelectionDate(), r.getOfferReleaseDate(), o.getResponseDate(),
                r.getExpectedJoiningDate(), o.getActualJoiningDate(), LocalDate.now());

        if (o.getVerifiedAt() != null && !(sameNumber(o.getAnnualCtc(), ctc)
                && Objects.equals(o.getEmploymentType(), employmentType)
                && Objects.equals(o.getSelectionDate(), r.getSelectionDate())
                && Objects.equals(o.getOfferReleaseDate(), r.getOfferReleaseDate()))) {
            throw ApiException.conflict("The offer letter is verified. Undo the verification before changing the package, "
                    + "employment type or offer dates.");
        }

        PlacementOffer before = copy(o);
        o.setEmploymentType(employmentType);
        o.setWorkLocation(location);
        o.setAnnualCtc(ctc);
        o.setSelectionDate(r.getSelectionDate());
        o.setOfferReleaseDate(r.getOfferReleaseDate());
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
        audit.change(id, action, "expectedJoiningDate", before.getExpectedJoiningDate(), r.getExpectedJoiningDate(), null, actor);
        audit.change(id, action, "followUpDate", before.getFollowUpDate(), r.getFollowUpDate(), null, actor);
        audit.change(id, action, "notes", before.getNotes(), notes, null, actor);
    }

    // ── offer lifecycle ──────────────────────────────────────────────────────

    /** Staff changes: send the offer to the student, reopen it for a new answer, or withdraw it. */
    @Transactional
    public void changeOfferStatus(Long applicationId, StatusRequest r, String actor) {
        OfferStatus to = parse(OfferStatus.class, r.getStatus(), "offer status");
        if (OfferRules.isStudentDecision(to)) {
            throw ApiException.forbidden("Only the student can accept or decline an offer.");
        }
        move(applicationId, r.getVersion(), to, r.getReason(), actor, "OFFER_STATUS");
    }

    /** The student's own answer. The caller has checked that the offer belongs to this student. */
    @Transactional
    public void recordStudentDecision(Long applicationId, Long version, boolean accepted, String reason, String actor) {
        move(applicationId, version, accepted ? OfferStatus.ACCEPTED : OfferStatus.DECLINED, reason, actor, STUDENT_RESPONSE);
    }

    private void move(Long applicationId, Long version, OfferStatus to, String rawReason, String actor, String action) {
        PlacementOffer o = requireOffer(applicationId);
        checkVersion(o, version);
        lock(o); // the letter can be verified at the same moment
        OfferStatus from = o.getOfferStatus();
        if (o.getJoiningStatus() == JoiningStatus.JOINED) {
            throw ApiException.conflict("The student has joined. Change the joining status first.");
        }
        if (!OfferRules.canMove(from, to)) {
            throw ApiException.conflict("An offer cannot move from " + label(from) + " to " + label(to) + ".");
        }
        String reason = reason(rawReason, OfferRules.needsReason(from, to));
        if (to == OfferStatus.ACCEPTED && !offers.findByRegdnoAndOfferStatus(o.getRegdno(), OfferStatus.ACCEPTED).isEmpty()) {
            throw alreadyAccepted();
        }

        LocalDate oldResponse = o.getResponseDate();
        if (OfferRules.isStudentDecision(to)) o.setResponseDate(LocalDate.now()); // never supplied by the caller
        else if (to == OfferStatus.PENDING_RESPONSE) o.setResponseDate(null);

        JoiningStatus oldJoining = o.getJoiningStatus();
        if (from == OfferStatus.ACCEPTED) o.setJoiningStatus(JoiningStatus.PENDING); // no longer the final offer
        o.setOfferStatus(to);
        syncVerification(o, documents.findFirstByOfferIdAndDocumentTypeAndDeletedAtIsNull(o.getId(), Type.OFFER_LETTER.name()).orElse(null));
        o = save(o, actor);

        Long id = o.getId();
        audit.change(id, action, "offerStatus", from, to, reason, actor);
        audit.change(id, action, "responseDate", oldResponse, o.getResponseDate(), reason, actor);
        audit.change(id, "JOINING_STATUS", "joiningStatus", oldJoining, o.getJoiningStatus(), reason, actor);

        switch (to) {
            case PENDING_RESPONSE -> notifyStudent(o, from == OfferStatus.RECEIVED
                    ? StudentNotification.Type.OFFER_SENT : StudentNotification.Type.OFFER_REOPENED);
            case WITHDRAWN -> notifyStudent(o, StudentNotification.Type.OFFER_WITHDRAWN);
            default -> { } // the student's own answer
        }
    }

    /** Reasons are not included: a withdrawal reason is internal, a rejection reason is shown in My Offers. */
    void notifyStudent(PlacementOffer o, StudentNotification.Type type) {
        notifications.send(o.getRegdno(), type, requireSelected(o.getApplicationId()).getDrive());
    }

    /** The letter was verified, or its verification undone. Call with the offer locked. */
    void letterVerificationChanged(PlacementOffer o, PlacementOfferDocument letter, String actor) {
        LocalDateTime before = o.getVerifiedAt();
        syncVerification(o, letter);
        // Undecided offers keep their version, so a student answering at this moment is not turned away.
        if (!Objects.equals(before, o.getVerifiedAt())) save(o, actor);
    }

    /**
     * The offer's VERIFIED_AT / VERIFIED_BY mirror its letter while the offer is accepted, and are empty
     * otherwise. So there is one verification to perform, and accepting never verifies anything.
     */
    private static void syncVerification(PlacementOffer o, PlacementOfferDocument letter) {
        boolean on = o.getOfferStatus() == OfferStatus.ACCEPTED && letter != null
                && letter.getVerificationStatus() == Verification.VERIFIED;
        o.setVerifiedAt(on ? letter.getVerifiedAt() : null);
        o.setVerifiedBy(on ? letter.getVerifiedBy() : null);
    }

    /** Who gave the current answer and when; empty while the student has not decided. */
    Optional<OfferDecision> decision(PlacementOffer o) {
        if (!OfferRules.isStudentDecision(o.getOfferStatus())) return Optional.empty();
        return history.findLatestStatusChange(o.getId(), o.getOfferStatus().name())
                .map(h -> OfferDecision.builder().at(str(h.getCreatedAt())).by(h.getActor())
                        .byStudent(STUDENT_RESPONSE.equals(h.getAction())).reason(h.getReason()).build());
    }

    // ── joining lifecycle ────────────────────────────────────────────────────

    @Transactional
    public void changeJoiningStatus(Long applicationId, StatusRequest r, String actor) {
        PlacementOffer o = requireOffer(applicationId);
        checkVersion(o, r.getVersion());
        JoiningStatus from = o.getJoiningStatus();
        JoiningStatus to = parse(JoiningStatus.class, r.getStatus(), "joining status");
        if (!o.isConfirmed()) {
            throw ApiException.conflict("Joining can be tracked only after the student accepts and the offer letter is verified.");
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
        return ApiException.conflict("Another offer has already been accepted. "
                + "The placement office must reopen or withdraw that one first.");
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

    private static OfferView view(PlacementOffer o, OfferDecision decision) {
        return OfferView.builder()
                .version(o.getVersion())
                .offerStatus(o.getOfferStatus().name()).joiningStatus(o.getJoiningStatus().name())
                .finalOffer(o.getOfferStatus() == OfferStatus.ACCEPTED).confirmed(o.isConfirmed())
                .employmentType(o.getEmploymentType()).workLocation(o.getWorkLocation()).annualCtc(dbl(o.getAnnualCtc()))
                .selectionDate(str(o.getSelectionDate())).offerReleaseDate(str(o.getOfferReleaseDate()))
                .responseDate(str(o.getResponseDate())).expectedJoiningDate(str(o.getExpectedJoiningDate()))
                .actualJoiningDate(str(o.getActualJoiningDate())).followUpDate(str(o.getFollowUpDate()))
                .notes(o.getNotes()).verifiedAt(str(o.getVerifiedAt())).verifiedBy(o.getVerifiedBy())
                .updatedAt(str(o.getUpdatedAt())).updatedBy(o.getUpdatedBy()).decision(decision)
                .nextOfferStatuses(OfferRules.nextStaffStatuses(o).stream().sorted()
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
                .expectedJoiningDate(o.getExpectedJoiningDate())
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
