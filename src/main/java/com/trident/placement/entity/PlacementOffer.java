package com.trident.placement.entity;

import com.trident.placement.enums.JoiningStatus;
import com.trident.placement.enums.OfferStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Offer and joining details of one selected (APPROVED) application.
 * Whether a student is "placed" is still decided by the application status, not by this table.
 */
@Entity
@Table(name = "PLACEMENT_OFFER")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlacementOffer {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "placement_offer_seq")
    @SequenceGenerator(name = "placement_offer_seq", sequenceName = "SEQ_PLACEMENT_OFFER", allocationSize = 1)
    @Column(name = "OFFER_ID")
    private Long id;

    @Column(name = "APPLICATION_ID", nullable = false, updatable = false)
    private Long applicationId;

    @Column(name = "REGDNO", nullable = false, updatable = false, length = 255)
    private String regdno;

    @Enumerated(EnumType.STRING)
    @Column(name = "OFFER_STATUS", nullable = false, length = 20)
    private OfferStatus offerStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "JOINING_STATUS", nullable = false, length = 20)
    @Builder.Default
    private JoiningStatus joiningStatus = JoiningStatus.PENDING;

    @Column(name = "EMPLOYMENT_TYPE", length = 50)
    private String employmentType;

    @Column(name = "WORK_LOCATION", length = 255)
    private String workLocation;

    /** Lakhs per annum, as on the offer. */
    @Column(name = "ANNUAL_CTC", precision = 6, scale = 2)
    private BigDecimal annualCtc;

    @Column(name = "SELECTION_DATE")
    private LocalDate selectionDate;

    @Column(name = "OFFER_RELEASE_DATE")
    private LocalDate offerReleaseDate;

    @Column(name = "RESPONSE_DATE")
    private LocalDate responseDate;

    @Column(name = "EXPECTED_JOINING_DATE")
    private LocalDate expectedJoiningDate;

    @Column(name = "ACTUAL_JOINING_DATE")
    private LocalDate actualJoiningDate;

    @Column(name = "FOLLOW_UP_DATE")
    private LocalDate followUpDate;

    @Column(name = "NOTES", length = 1000)
    private String notes;

    /** Copy of the offer letter's verification while the offer is accepted; see PlacementOfferService. */
    @Column(name = "VERIFIED_AT")
    private LocalDateTime verifiedAt;

    @Column(name = "VERIFIED_BY", length = 255)
    private String verifiedBy;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "CREATED_BY", nullable = false, updatable = false, length = 255)
    private String createdBy;

    @Column(name = "UPDATED_AT", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "UPDATED_BY", nullable = false, length = 255)
    private String updatedBy;

    @Version
    @Column(name = "ROW_VERSION", nullable = false)
    private Long version;

    public boolean isConfirmed() {
        return offerStatus == OfferStatus.ACCEPTED && verifiedAt != null;
    }

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
