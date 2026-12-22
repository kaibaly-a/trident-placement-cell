package com.trident.placement.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.Immutable;

import java.time.LocalDateTime;

/** One append-only history entry of an offer. */
@Entity
@Immutable
@Table(name = "PLACEMENT_OFFER_AUDIT")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlacementOfferAudit {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "placement_offer_audit_seq")
    @SequenceGenerator(name = "placement_offer_audit_seq", sequenceName = "SEQ_PLACEMENT_OFFER_AUDIT", allocationSize = 1)
    @Column(name = "AUDIT_ID")
    private Long id;

    @Column(name = "OFFER_ID", nullable = false)
    private Long offerId;

    @Column(name = "ACTION", nullable = false, length = 40)
    private String action;

    @Column(name = "FIELD_NAME", length = 60)
    private String fieldName;

    @Column(name = "OLD_VALUE", length = 1000)
    private String oldValue;

    @Column(name = "NEW_VALUE", length = 1000)
    private String newValue;

    @Column(name = "REASON", length = 500)
    private String reason;

    @Column(name = "ACTOR", nullable = false, length = 255)
    private String actor;

    @Column(name = "CREATED_AT", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
