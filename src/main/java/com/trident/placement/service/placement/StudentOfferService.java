package com.trident.placement.service.placement;

import com.trident.placement.dto.student.StudentOfferDtos.OfferLetter;
import com.trident.placement.dto.student.StudentOfferDtos.OfferResponseRequest;
import com.trident.placement.dto.student.StudentOfferDtos.StudentOffer;
import com.trident.placement.dto.student.StudentOfferDtos.StudentOffers;
import com.trident.placement.dto.tpo.PlacementDtos.OfferDecision;
import com.trident.placement.entity.Application;
import com.trident.placement.entity.PlacementOffer;
import com.trident.placement.entity.PlacementOfferDocument;
import com.trident.placement.entity.PlacementOfferDocument.Type;
import com.trident.placement.entity.PlacementOfferDocument.Verification;
import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.enums.OfferStatus;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.AdminApplicationRepository;
import com.trident.placement.repository.PlacementOfferDocumentRepository;
import com.trident.placement.repository.PlacementOfferRepository;
import com.trident.placement.service.placement.PlacementDocumentService.OpenedDocument;
import com.trident.placement.storage.UploadValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * What a student can do with their own offers: see them, accept or decline once the TPO has sent the
 * offer (status PENDING_RESPONSE), and upload the letter of the offer they accepted. The decision is
 * the student's alone; verifying the letter stays with the TPO.
 * regdno always comes from the signed-in account, never from the request.
 */
@Service
@RequiredArgsConstructor
public class StudentOfferService {

    private final AdminApplicationRepository applications;
    private final PlacementOfferRepository offers;
    private final PlacementOfferDocumentRepository documents;
    private final PlacementOfferService placements;
    private final PlacementDocumentService placementDocuments;
    private final UploadValidator uploads;

    @Transactional(readOnly = true)
    public StudentOffers list(String regdno, String actor) {
        List<StudentOffer> list = applications.findByRegdnoWithDrive(regdno).stream()
                .filter(a -> a.getStatus() == ApplicationStatus.APPROVED)
                .map(a -> view(a, offers.findByApplicationId(a.getId()).orElse(null), actor))
                .toList();
        return StudentOffers.builder().offers(list).maxFileBytes(uploads.maxPdfBytes()).build();
    }

    @Transactional
    public void respond(String regdno, Long applicationId, OfferResponseRequest r, String actor) {
        PlacementOffer o = requireOwn(regdno, applicationId);
        if (r.getAccepted() == null) throw ApiException.badRequest("Choose Accept or Decline.");
        if (o.getOfferStatus() != OfferStatus.PENDING_RESPONSE) {
            throw ApiException.conflict("This offer is not waiting for your response. Contact the placement office to change it.");
        }
        if (r.getAccepted() && !offers.findByRegdnoAndOfferStatus(regdno, OfferStatus.ACCEPTED).isEmpty()) {
            throw ApiException.conflict("You have already accepted another offer. Contact the placement office to change it.");
        }
        placements.recordStudentDecision(applicationId, r.getVersion(), r.getAccepted(), r.getReason(), actor);
    }

    public void uploadLetter(String regdno, Long applicationId, byte[] content, String fileName, String actor) {
        PlacementOffer o = requireOwn(regdno, applicationId);
        if (o.getOfferStatus() == OfferStatus.PENDING_RESPONSE) throw ApiException.conflict("Accept the offer before uploading its letter.");
        if (!letterStage(o)) throw ApiException.conflict("The offer letter cannot be changed at this stage. Contact the placement office.");
        placementDocuments.uploadLetterAsStudent(o, content, fileName, actor);
    }

    /** The current offer letter only; joining documents are for the placement office. */
    public OpenedDocument openLetter(String regdno, Long applicationId, boolean inline, String actor) {
        PlacementOffer o = requireOwn(regdno, applicationId);
        PlacementOfferDocument letter = o.getOfferStatus() == OfferStatus.RECEIVED ? null : letter(o);
        if (letter == null) throw ApiException.notFound("No offer letter has been uploaded.");
        return placementDocuments.open(applicationId, letter.getId(), inline, actor);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** Another student's offer, or one that does not exist, gives the same answer. */
    private PlacementOffer requireOwn(String regdno, Long applicationId) {
        placements.requireSelected(applicationId);
        return offers.findByApplicationId(applicationId)
                .filter(o -> o.getRegdno().equals(regdno))
                .orElseThrow(() -> ApiException.notFound("Offer not found."));
    }

    private static boolean letterStage(PlacementOffer o) {
        return o.getOfferStatus() == OfferStatus.ACCEPTED && o.getVerifiedAt() == null;
    }

    private PlacementOfferDocument letter(PlacementOffer o) {
        return documents.findFirstByOfferIdAndDocumentTypeAndDeletedAtIsNull(o.getId(), Type.OFFER_LETTER.name()).orElse(null);
    }

    private StudentOffer view(Application a, PlacementOffer o, String actor) {
        StudentOffer.StudentOfferBuilder b = StudentOffer.builder()
                .applicationId(a.getId()).company(a.getDrive().getCompanyName()).role(a.getDrive().getRole());
        if (o == null || o.getOfferStatus() == OfferStatus.RECEIVED) return b.status("PREPARING").build();

        PlacementOfferDocument letter = letter(o);
        OfferDecision decision = placements.decision(o).orElse(null);
        return b.status(o.getOfferStatus().name()).version(o.getVersion()).confirmed(o.isConfirmed())
                .joiningStatus(o.getOfferStatus() == OfferStatus.ACCEPTED ? o.getJoiningStatus().name() : null)
                .employmentType(o.getEmploymentType()).workLocation(o.getWorkLocation())
                .annualCtc(o.getAnnualCtc() == null ? null : o.getAnnualCtc().doubleValue())
                .offerReleaseDate(str(o.getOfferReleaseDate())).responseDate(str(o.getResponseDate()))
                .expectedJoiningDate(str(o.getExpectedJoiningDate())).actualJoiningDate(str(o.getActualJoiningDate()))
                .decidedAt(decision == null ? null : decision.getAt()).decidedByMe(decision != null && decision.isByStudent())
                .canRespond(o.getOfferStatus() == OfferStatus.PENDING_RESPONSE)
                .canUploadLetter(letterStage(o) && PlacementDocumentService.studentCanReplace(letter, actor))
                .letter(letter == null ? null : OfferLetter.builder()
                        .id(letter.getId()).fileName(letter.getOriginalFileName()).fileSize(letter.getFileSize())
                        .uploadedAt(str(letter.getUploadedAt())).uploadedByMe(letter.getUploadedBy().equalsIgnoreCase(actor))
                        .verificationStatus(letter.getVerificationStatus().name()).verifiedAt(str(letter.getVerifiedAt()))
                        .rejectionReason(letter.getVerificationStatus() == Verification.REJECTED ? letter.getVerificationNote() : null)
                        .build())
                .build();
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
