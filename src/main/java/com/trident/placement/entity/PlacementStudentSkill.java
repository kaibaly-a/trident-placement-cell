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

/** One skill of a student (PLACEMENT_STUDENT_SKILL). */
@Entity
@Table(name = "PLACEMENT_STUDENT_SKILL")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlacementStudentSkill {

    public static final String TECHNICAL = "TECHNICAL";
    public static final String SOFT = "SOFT";

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "placement_skill_seq")
    @SequenceGenerator(name = "placement_skill_seq", sequenceName = "SEQ_PLACEMENT_SKILL", allocationSize = 1)
    @Column(name = "SKILL_ID")
    private Long id;

    @Column(name = "REGDNO", nullable = false, length = 255)
    private String regdno;

    /** TECHNICAL | SOFT */
    @Column(name = "CATEGORY", nullable = false, length = 20)
    private String category;

    @Column(name = "SKILL_NAME", nullable = false, length = 60)
    private String name;

    /** Lower-case, single-spaced name; unique per student. */
    @Column(name = "SKILL_KEY", nullable = false, length = 60)
    private String skillKey;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT", nullable = false)
    private LocalDateTime updatedAt;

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
