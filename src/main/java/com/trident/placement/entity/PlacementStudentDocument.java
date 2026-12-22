package com.trident.placement.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Metadata of an uploaded student document (PLACEMENT_STUDENT_DOCUMENT).
 * The file itself lives in the configured {@code FileStorageService} under {@link #storageKey}.
 */
@Entity
@Table(name = "PLACEMENT_STUDENT_DOCUMENT")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlacementStudentDocument {

    public enum Type { RESUME, PROFILE_PHOTO, CERTIFICATE }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "placement_document_seq")
    @SequenceGenerator(name = "placement_document_seq", sequenceName = "SEQ_PLACEMENT_DOCUMENT", allocationSize = 1)
    @Column(name = "DOCUMENT_ID")
    private Long id;

    @Column(name = "REGDNO", nullable = false, length = 255)
    private String regdno;

    @Column(name = "DOCUMENT_TYPE", nullable = false, length = 20)
    private String documentType;

    @Column(name = "TITLE", length = 150)
    private String title;

    /** Shown to the user only; never used to build a path. */
    @Column(name = "ORIGINAL_FILE_NAME", nullable = false, length = 255)
    private String originalFileName;

    @Column(name = "STORAGE_PROVIDER", nullable = false, length = 20)
    private String storageProvider;

    @Column(name = "STORAGE_KEY", nullable = false, length = 500)
    private String storageKey;

    @Column(name = "CONTENT_TYPE", nullable = false, length = 100)
    private String contentType;

    @Column(name = "FILE_SIZE", nullable = false)
    private Long fileSize;

    @Column(name = "CHECKSUM_SHA256", nullable = false, length = 64)
    private String checksumSha256;

    @Column(name = "UPLOADED_AT", nullable = false, updatable = false)
    private LocalDateTime uploadedAt;

    @Column(name = "UPDATED_AT", nullable = false)
    private LocalDateTime updatedAt;

    /** Set when the document was replaced or deleted; null = active. */
    @Column(name = "DELETED_AT")
    private LocalDateTime deletedAt;

    @PrePersist
    protected void onCreate() {
        uploadedAt = LocalDateTime.now();
        updatedAt = uploadedAt;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
