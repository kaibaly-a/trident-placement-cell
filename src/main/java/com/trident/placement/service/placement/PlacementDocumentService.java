package com.trident.placement.service.placement;

import com.trident.placement.dto.tpo.PlacementDtos.VerifyDocumentRequest;
import com.trident.placement.entity.PlacementOffer;
import com.trident.placement.entity.PlacementOfferDocument;
import com.trident.placement.entity.PlacementOfferDocument.Type;
import com.trident.placement.entity.PlacementOfferDocument.Verification;
import com.trident.placement.entity.StudentNotification;
import com.trident.placement.enums.JoiningStatus;
import com.trident.placement.enums.OfferStatus;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.PlacementOfferDocumentRepository;
import com.trident.placement.storage.FileStorageService;
import com.trident.placement.storage.StorageKeys;
import com.trident.placement.storage.UploadValidator;
import com.trident.placement.storage.UploadValidator.ValidatedFile;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * Offer letters and joining confirmations, using the same validation and private storage as
 * student documents. The file is written first and removed again if the database save fails;
 * a replaced file is removed only after the new row has been committed.
 */
@Slf4j
@Service
public class PlacementDocumentService {

    private final PlacementOfferService placements;
    private final PlacementOfferDocumentRepository documents;
    private final OfferAudit audit;
    private final FileStorageService storage;
    private final UploadValidator validator;
    private final TransactionTemplate tx;
    private final boolean purgeFileOnDelete;

    public PlacementDocumentService(PlacementOfferService placements, PlacementOfferDocumentRepository documents,
                                    OfferAudit audit, FileStorageService storage, UploadValidator validator,
                                    PlatformTransactionManager transactionManager,
                                    @Value("${app.documents.purge-file-on-delete:true}") boolean purgeFileOnDelete) {
        this.placements = placements;
        this.documents = documents;
        this.audit = audit;
        this.storage = storage;
        this.validator = validator;
        this.tx = new TransactionTemplate(transactionManager);
        this.purgeFileOnDelete = purgeFileOnDelete;
    }

    /** Adds the document, replacing the current one of the same type. New files start unverified. */
    public void upload(Long applicationId, String rawType, byte[] content, String originalName, String actor) {
        store(placements.requireOffer(applicationId), parseType(rawType), content, originalName, actor, false);
    }

    /** The student's own offer letter. Ownership and offer status are checked by StudentOfferService. */
    public void uploadLetterAsStudent(PlacementOffer offer, byte[] content, String originalName, String actor) {
        store(offer, Type.OFFER_LETTER, content, originalName, actor, true);
    }

    /** A student may replace their own unchecked upload or a rejected letter, never one the TPO relies on. */
    static boolean studentCanReplace(PlacementOfferDocument letter, String actor) {
        return letter == null || letter.getVerificationStatus() == Verification.REJECTED
                || (letter.getVerificationStatus() == Verification.PENDING && letter.getUploadedBy().equalsIgnoreCase(actor));
    }

    private void store(PlacementOffer offer, Type type, byte[] content, String originalName, String actor, boolean byStudent) {
        if (type == Type.JOINING_CONFIRMATION && offer.getOfferStatus() != OfferStatus.ACCEPTED) {
            throw ApiException.conflict("A joining confirmation can be added only for an accepted offer.");
        }
        if (type == Type.OFFER_LETTER) ensureLetterChangeable(offer, null);
        ValidatedFile file = validator.validate(UploadValidator.Kind.PDF, content, originalName);

        String key = StorageKeys.forStudent(offer.getRegdno(), "offers", file.extension());
        try {
            storage.store(key, file.bytes());
        } catch (IOException e) {
            log.error("Could not store placement document for offer {}: {}", offer.getId(), e.getMessage());
            throw saveFailed();
        }

        String[] replacedKey = new String[1];
        try {
            tx.executeWithoutResult(status -> {
                placements.lock(offer);
                documents.findFirstByOfferIdAndDocumentTypeAndDeletedAtIsNull(offer.getId(), type.name()).ifPresent(old -> {
                    if (byStudent && !studentCanReplace(old, actor)) {
                        throw ApiException.conflict("The placement office already has your offer letter. Contact them to change it.");
                    }
                    if (type == Type.OFFER_LETTER) ensureLetterChangeable(offer, old);
                    old.setDeletedAt(LocalDateTime.now());
                    documents.saveAndFlush(old); // first, because only one current row per type is allowed
                    replacedKey[0] = old.getStorageKey();
                });
                documents.saveAndFlush(PlacementOfferDocument.builder()
                        .offerId(offer.getId()).documentType(type).originalFileName(file.originalName())
                        .storageProvider(storage.providerName()).storageKey(key).contentType(file.contentType())
                        .fileSize((long) file.bytes().length).checksumSha256(file.sha256()).uploadedBy(actor).build());
                audit.change(offer.getId(), byStudent ? "STUDENT_UPLOAD" : replacedKey[0] == null ? "DOCUMENT_UPLOADED" : "DOCUMENT_REPLACED",
                        type.name(), null, file.originalName(), null, actor);
            });
        } catch (ApiException e) {
            deleteQuietly(key);
            throw e;
        } catch (RuntimeException e) {
            deleteQuietly(key);
            log.error("Saving placement document failed for offer {}: {}", offer.getId(), e.getMessage());
            throw saveFailed();
        }
        if (replacedKey[0] != null && purgeFileOnDelete) deleteQuietly(replacedKey[0]);
    }

    /**
     * VERIFIED or REJECTED; for an offer letter also PENDING, which undoes a verification made by mistake.
     * Verifying the letter is the only verification step: see PlacementOfferService.syncVerification.
     */
    public void verify(Long applicationId, Long documentId, VerifyDocumentRequest r, String actor) {
        Verification to;
        try {
            to = Verification.valueOf(r.getStatus() == null ? "" : r.getStatus().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Choose Verified or Rejected.");
        }
        String note = OfferRules.text(r.getNote(), "Note", OfferRules.MAX_REASON);
        if (to != Verification.VERIFIED && note == null) {
            throw ApiException.badRequest(to == Verification.REJECTED ? "Enter why the document is rejected."
                    : "Enter why the verification is undone.");
        }

        tx.executeWithoutResult(status -> {
            PlacementOffer offer = placements.requireOffer(applicationId);
            placements.lock(offer);
            PlacementOfferDocument doc = require(offer, documentId);
            boolean letter = doc.getDocumentType() == Type.OFFER_LETTER;
            Verification from = doc.getVerificationStatus();
            // Accepted before both steps were merged: the letter is verified but the offer is not marked yet.
            boolean finishOld = letter && from == Verification.VERIFIED && offer.getVerifiedAt() == null
                    && offer.getOfferStatus() == OfferStatus.ACCEPTED;
            if (to == Verification.VERIFIED && from == Verification.VERIFIED && !finishOld) {
                throw ApiException.conflict("This document is already verified.");
            }
            if (to == Verification.REJECTED && letter) ensureLetterChangeable(offer, doc);
            if (to == Verification.PENDING) {
                if (!letter || from != Verification.VERIFIED) throw ApiException.conflict("Only a verified offer letter can be undone.");
                if (offer.getJoiningStatus() != JoiningStatus.PENDING) {
                    throw ApiException.conflict("Set the joining status back to Pending before undoing the verification.");
                }
            }
            doc.setVerificationStatus(to);
            doc.setVerificationNote(to == Verification.PENDING ? null : note);
            doc.setVerifiedAt(to == Verification.PENDING ? null : LocalDateTime.now());
            doc.setVerifiedBy(to == Verification.PENDING ? null : actor);
            documents.saveAndFlush(doc);
            if (letter) placements.letterVerificationChanged(offer, doc, actor);
            String action = to == Verification.PENDING ? "DOCUMENT_UNVERIFIED" : "DOCUMENT_" + to.name();
            if (from == to) audit.event(offer.getId(), action, doc.getDocumentType().name(), note, actor);
            else audit.change(offer.getId(), action, doc.getDocumentType().name(), from, to, note, actor);
            // Only while the student has this offer in hand, and only when the outcome is new.
            if (letter && from != to && to != Verification.PENDING
                    && (offer.getOfferStatus() == OfferStatus.PENDING_RESPONSE || offer.getOfferStatus() == OfferStatus.ACCEPTED)) {
                placements.notifyStudent(offer, to == Verification.VERIFIED
                        ? StudentNotification.Type.LETTER_VERIFIED : StudentNotification.Type.LETTER_REJECTED);
            }
        });
    }

    public void delete(Long applicationId, Long documentId, String rawReason, String actor) {
        String reason = OfferRules.text(rawReason, "Reason", OfferRules.MAX_REASON);
        if (reason == null) throw ApiException.badRequest("Enter a reason for removing this document.");
        String key = tx.execute(status -> {
            PlacementOffer offer = placements.requireOffer(applicationId);
            placements.lock(offer);
            PlacementOfferDocument doc = require(offer, documentId);
            if (doc.getDocumentType() == Type.OFFER_LETTER) ensureLetterChangeable(offer, doc);
            doc.setDeletedAt(LocalDateTime.now());
            documents.saveAndFlush(doc);
            audit.change(offer.getId(), "DOCUMENT_REMOVED", doc.getDocumentType().name(), doc.getOriginalFileName(), null, reason, actor);
            return doc.getStorageKey();
        });
        if (purgeFileOnDelete) deleteQuietly(key);
    }

    public record OpenedDocument(PlacementOfferDocument document, InputStream content) {
    }

    /** Opens the file and records who opened it. */
    public OpenedDocument open(Long applicationId, Long documentId, boolean inline, String actor) {
        PlacementOffer offer = placements.requireOffer(applicationId);
        PlacementOfferDocument doc = require(offer, documentId);
        InputStream in;
        try {
            in = storage.open(doc.getStorageKey());
        } catch (IOException | IllegalArgumentException e) {
            log.error("Stored file missing for placement document {}: {}", doc.getId(), e.getMessage());
            throw ApiException.notFound("The file could not be found. Please upload it again.");
        }
        try {
            tx.executeWithoutResult(status -> audit.change(offer.getId(), inline ? "DOCUMENT_VIEWED" : "DOCUMENT_DOWNLOADED",
                    doc.getDocumentType().name(), null, doc.getOriginalFileName(), null, actor));
        } catch (RuntimeException e) { // access that cannot be recorded is not given
            try {
                in.close();
            } catch (IOException ignored) {
                // nothing more to do
            }
            throw e;
        }
        return new OpenedDocument(doc, in);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** A verified letter cannot change underneath its verification, whether or not the student has accepted. */
    private static void ensureLetterChangeable(PlacementOffer offer, PlacementOfferDocument letter) {
        if (offer.getVerifiedAt() != null || (letter != null && letter.getVerificationStatus() == Verification.VERIFIED)) {
            throw ApiException.conflict("The offer letter is verified. Undo the verification before changing it.");
        }
    }

    private PlacementOfferDocument require(PlacementOffer offer, Long documentId) {
        return documents.findByIdAndOfferIdAndDeletedAtIsNull(documentId, offer.getId())
                .orElseThrow(() -> ApiException.notFound("Document not found."));
    }

    private static Type parseType(String raw) {
        try {
            return Type.valueOf(raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Document type must be OFFER_LETTER or JOINING_CONFIRMATION.");
        }
    }

    private static ApiException saveFailed() {
        return new ApiException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "The file could not be saved. Please try again.");
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Could not delete stored file {}: {}", key, e.getMessage());
        }
    }
}
