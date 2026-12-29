package com.trident.placement.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * A message to one student about a drive, offer or offer letter. Round and final results are in
 * {@link ShortlistNotification}. Table: db/placement/V4__student_notification_create.sql
 */
@Entity
@Table(name = "STUDENT_NOTIFICATION")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class StudentNotification {

    public enum Type {DRIVE_PUBLISHED, DRIVE_UPDATED, OFFER_SENT, OFFER_REOPENED, OFFER_WITHDRAWN, LETTER_VERIFIED, LETTER_REJECTED}

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "student_notification_seq")
    @SequenceGenerator(name = "student_notification_seq", sequenceName = "SEQ_STUDENT_NOTIFICATION", allocationSize = 1)
    @Column(name = "NOTIFICATION_ID")
    private Long id;

    @Column(name = "REGDNO", nullable = false, length = 255)
    private String regdno;

    @Enumerated(EnumType.STRING)
    @Column(name = "TYPE", nullable = false, length = 30)
    private Type type;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "DRIVE_ID", nullable = false)
    private Drive drive;

    /** What changed; only for DRIVE_UPDATED */
    @Column(name = "DETAIL", length = 1000)
    private String detail;

    @Column(name = "CREATED_AT", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "READ_AT")
    private LocalDateTime readAt;
}
