package com.trident.placement.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.Immutable;

import java.time.LocalDateTime;

/** One changed field of a drive; append-only. Table: db/placement/V5__drive_edit_create.sql */
@Entity
@Immutable
@Table(name = "DRIVE_CHANGE")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DriveChange {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "drive_change_seq")
    @SequenceGenerator(name = "drive_change_seq", sequenceName = "SEQ_DRIVE_CHANGE", allocationSize = 1)
    @Column(name = "CHANGE_ID")
    private Long id;

    @Column(name = "DRIVE_ID", nullable = false)
    private Long driveId;

    @Column(name = "FIELD_NAME", nullable = false, length = 60)
    private String fieldName;

    @Column(name = "OLD_VALUE", length = 1000)
    private String oldValue;

    @Column(name = "NEW_VALUE", length = 1000)
    private String newValue;

    @Column(name = "ACTOR", nullable = false, length = 255)
    private String actor;

    /** The same for every field of one edit */
    @Column(name = "CREATED_AT", nullable = false)
    private LocalDateTime createdAt;
}
