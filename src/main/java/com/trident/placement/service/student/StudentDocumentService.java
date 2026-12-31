package com.trident.placement.service.student;

import com.trident.placement.entity.PlacementStudentDocument;
import com.trident.placement.entity.PlacementStudentDocument.Type;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.PlacementStudentDocumentRepository;
import com.trident.placement.storage.FileStorageService;
import com.trident.placement.storage.StorageKeys;
import com.trident.placement.storage.UploadValidator;
import com.trident.placement.storage.UploadValidator.ValidatedFile;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Resume, certificate and profile-photo files of a student.
 *
 * Consistency between storage and Oracle:
 *  upload  : file is written first; if the database insert fails, the new file is deleted again.
 *  replace : the old row is marked deleted and the new row inserted in ONE transaction; the old
 *            file is removed only after that transaction has committed.
 *  delete  : row marked deleted (kept for traceability); the file is removed after commit when
 *            app.documents.purge-file-on-delete=true.
 * Every document is looked up together with its owner. Students get their number from the token; staff
 * may only read (TpoStudentDocumentController).
 */
@Slf4j
@Service
public class StudentDocumentService {

    /** Dedicated logger for document access, so it can be routed to a separate audit log. */
    private static final Logger AUDIT = LoggerFactory.getLogger("AUDIT.StudentDocuments");

    private final PlacementStudentDocumentRepository documents;
    private final FileStorageService storage;
    private final UploadValidator validator;
    private final TransactionTemplate tx;

    private final int maxCertificates;
    private final boolean canDeleteResume;
    private final boolean canDeleteCertificates;
    private final boolean canDeletePhoto;
    private final boolean purgeFileOnDelete;

    public StudentDocumentService(PlacementStudentDocumentRepository documents,
                                  FileStorageService storage,
                                  UploadValidator validator,
                                  PlatformTransactionManager transactionManager,
                                  @Value("${app.documents.max-certificates:20}") int maxCertificates,
                                  @Value("${app.documents.student-can-delete-resume:false}") boolean canDeleteResume,
                                  @Value("${app.documents.student-can-delete-certificates:true}") boolean canDeleteCertificates,
                                  @Value("${app.documents.student-can-delete-photo:true}") boolean canDeletePhoto,
                                  @Value("${app.documents.purge-file-on-delete:true}") boolean purgeFileOnDelete) {
        this.documents = documents;
        this.storage = storage;
        this.validator = validator;
        this.tx = new TransactionTemplate(transactionManager);
        this.maxCertificates = maxCertificates;
        this.canDeleteResume = canDeleteResume;
        this.canDeleteCertificates = canDeleteCertificates;
        this.canDeletePhoto = canDeletePhoto;
        this.purgeFileOnDelete = purgeFileOnDelete;
    }

    // ── policy (exposed to the page) ─────────────────────────────────────────

    public int maxCertificates() {
        return maxCertificates;
    }

    public boolean canDelete(String type) {
        if (Type.RESUME.name().equals(type)) return canDeleteResume;
        if (Type.CERTIFICATE.name().equals(type)) return canDeleteCertificates;
        return canDeletePhoto;
    }

    public long maxPdfBytes() {
        return validator.maxPdfBytes();
    }

    public long maxPhotoBytes() {
        return validator.maxImageBytes();
    }

    // ── read ─────────────────────────────────────────────────────────────────

    public List<PlacementStudentDocument> list(String regdno) {
        return documents.findByRegdnoAndDeletedAtIsNullOrderByUploadedAtDesc(regdno);
    }

    /** Ownership-checked: another student's document id is reported as not found. */
    public PlacementStudentDocument get(String regdno, Long id) {
        if (id == null) throw ApiException.notFound("Document not found.");
        return documents.findByIdAndRegdnoAndDeletedAtIsNull(id, regdno)
                .orElseThrow(() -> ApiException.notFound("Document not found."));
    }

    public PlacementStudentDocument currentPhoto(String regdno) {
        return findCurrent(regdno, Type.PROFILE_PHOTO)
                .orElseThrow(() -> ApiException.notFound("No profile photo uploaded."));
    }

    public boolean fileExists(PlacementStudentDocument doc) {
        return storage.exists(doc.getStorageKey());
    }

    public InputStream open(PlacementStudentDocument doc, String actor, String purpose) {
        try {
            InputStream in = storage.open(doc.getStorageKey());
            AUDIT.info("action={} actor={} regdno={} documentId={} type={}", purpose, actor, doc.getRegdno(),
                    doc.getId(), doc.getDocumentType());
            return in;
        } catch (IOException | IllegalArgumentException e) {
            log.error("Stored file missing for document {} ({}): {}", doc.getId(), doc.getStorageKey(), e.getMessage());
            throw new ApiException(HttpStatus.NOT_FOUND, "The file could not be found. It needs to be uploaded again.");
        }
    }

    // ── write ────────────────────────────────────────────────────────────────

    /**
     * Uploads a resume (replaces the current one), a certificate (added) or a profile photo
     * (replaces the current one).
     */
    public PlacementStudentDocument upload(String regdno, Type type, byte[] content, String originalName,
                                           String title, String actor) {
        ValidatedFile file = validator.validate(type == Type.PROFILE_PHOTO ? UploadValidator.Kind.IMAGE
                : UploadValidator.Kind.PDF, content, originalName);

        String cleanTitle = null;
        if (type == Type.CERTIFICATE) {
            cleanTitle = ProfileRules.text(title, "Certificate title");
            if (cleanTitle == null) cleanTitle = stripExtension(file.originalName());
            if (documents.countByRegdnoAndDocumentTypeAndDeletedAtIsNull(regdno, type.name()) >= maxCertificates) {
                throw ApiException.badRequest("You can upload at most " + maxCertificates + " certificates. Delete one first.");
            }
            if (documents.existsByRegdnoAndDocumentTypeAndChecksumSha256AndDeletedAtIsNull(regdno, type.name(), file.sha256())) {
                throw ApiException.conflict("This certificate has already been uploaded.");
            }
        } else {
            PlacementStudentDocument current = findCurrent(regdno, type).orElse(null);
            if (current != null && file.sha256().equals(current.getChecksumSha256())) {
                return current; // identical file uploaded again: nothing to change
            }
        }

        String folder = type == Type.RESUME ? "resume" : type == Type.CERTIFICATE ? "certificates" : "profile";
        String key = StorageKeys.forStudent(regdno, folder, file.extension());
        try {
            storage.store(key, file.bytes());
        } catch (IOException e) {
            log.error("Could not store upload for {}: {}", regdno, e.getMessage());
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "The file could not be saved. Please try again.");
        }

        final String finalTitle = cleanTitle;
        final String[] replacedKey = new String[1];
        PlacementStudentDocument saved;
        try {
            saved = tx.execute(status -> {
                if (type != Type.CERTIFICATE) {
                    findCurrent(regdno, type).ifPresent(old -> {
                        old.setDeletedAt(LocalDateTime.now());
                        documents.saveAndFlush(old); // flush first: the unique index allows one active row
                        replacedKey[0] = old.getStorageKey();
                    });
                }
                return documents.saveAndFlush(PlacementStudentDocument.builder()
                        .regdno(regdno)
                        .documentType(type.name())
                        .title(finalTitle)
                        .originalFileName(file.originalName())
                        .storageProvider(storage.providerName())
                        .storageKey(key)
                        .contentType(file.contentType())
                        .fileSize((long) file.bytes().length)
                        .checksumSha256(file.sha256())
                        .build());
            });
        } catch (RuntimeException e) {
            deleteQuietly(key); // database failed: do not leave an orphaned file
            log.error("Saving document metadata failed for {}: {}", regdno, e.getMessage());
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "The file could not be saved. Please try again.");
        }

        if (replacedKey[0] != null && purgeFileOnDelete) deleteQuietly(replacedKey[0]);
        AUDIT.info("action={} actor={} regdno={} documentId={} type={} size={}",
                replacedKey[0] != null ? "REPLACE" : "UPLOAD", actor, regdno, saved.getId(), type, saved.getFileSize());
        return saved;
    }

    private Optional<PlacementStudentDocument> findCurrent(String regdno, Type type) {
        return documents.findByRegdnoAndDocumentTypeAndDeletedAtIsNullOrderByUploadedAtDesc(regdno, type.name())
                .stream()
                .findFirst();
    }

    public void delete(String regdno, Long id, String actor) {
        PlacementStudentDocument doc = get(regdno, id);
        if (!canDelete(doc.getDocumentType())) {
            throw ApiException.forbidden(Type.RESUME.name().equals(doc.getDocumentType())
                    ? "Your resume can be replaced but not deleted."
                    : "This document cannot be deleted.");
        }
        tx.executeWithoutResult(status -> {
            doc.setDeletedAt(LocalDateTime.now());
            documents.saveAndFlush(doc);
        });
        if (purgeFileOnDelete) deleteQuietly(doc.getStorageKey());
        AUDIT.info("action=DELETE actor={} regdno={} documentId={} type={}", actor, regdno, doc.getId(), doc.getDocumentType());
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Could not delete stored file {}: {}", key, e.getMessage());
        }
    }

    private static String stripExtension(String name) {
        int i = name.lastIndexOf('.');
        String base = i > 0 ? name.substring(0, i) : name;
        base = base.replaceAll("[^\\p{L}\\p{N} ,.'()&/\\-]", " ").trim().replaceAll("\\s+", " ");
        if (base.isEmpty()) base = "Certificate";
        return base.length() > ProfileRules.MAX_TEXT ? base.substring(0, ProfileRules.MAX_TEXT) : base;
    }
}
