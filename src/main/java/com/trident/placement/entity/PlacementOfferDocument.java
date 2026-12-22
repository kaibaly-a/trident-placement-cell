package com.trident.placement.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Metadata of an offer letter or joining confirmation. The file is in {@code FileStorageService}. */
@Entity
@Table(name = "PLACEMENT_OFFER_DOCUMENT")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlacementOfferDocument {

    public enum Type { OFFER_LETTER, JOINING_CONFIRMATION }

    public enum Verification { PENDING, VERIFIED, REJECTED }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "placement_offer_doc_seq")
    @SequenceGenerator(name = "placement_offer_doc_seq", sequenceName = "SEQ_PLACEMENT_OFFER_DOC", allocationSize = 1)
    @Column(name = "DOCUMENT_ID")
    private Long id;

    @Column(name = "OFFER_ID", nullable = false, updatable = false)
    private Long offerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "DOCUMENT_TYPE", nullable = false, length = 30)
    private Type documentType;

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

    @Enumerated(EnumType.STRING)
    @Column(name = "VERIFICATION_STATUS", nullable = false, length = 20)
    @Builder.Default
    private Verification verificationStatus = Verification.PENDING;

    @Column(name = "VERIFICATION_NOTE", length = 500)
    private String verificationNote;

    @Column(name = "VERIFIED_AT")
    private LocalDateTime verifiedAt;

    @Column(name = "VERIFIED_BY", length = 255)
    private String verifiedBy;

    @Column(name = "UPLOADED_AT", nullable = false, updatable = false)
    private LocalDateTime uploadedAt;

    @Column(name = "UPLOADED_BY", nullable = false, updatable = false, length = 255)
    private String uploadedBy;

    /** Set when the document was replaced or removed; null = current. */
    @Column(name = "DELETED_AT")
    private LocalDateTime deletedAt;

    @PrePersist
    protected void onCreate() {
        uploadedAt = LocalDateTime.now();
    }
}
