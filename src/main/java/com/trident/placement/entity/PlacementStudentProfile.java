package com.trident.placement.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Student-maintained professional information (PLACEMENT_STUDENT_PROFILE).
 * Academic data is never stored here: it is read from STUDENT / STUDENT_CAREER / STUDENT_CGPA.
 */
@Entity
@Table(name = "PLACEMENT_STUDENT_PROFILE")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlacementStudentProfile {

    @Id
    @Column(name = "REGDNO", length = 255)
    private String regdno;

    @Column(name = "CURRENT_LOCATION", length = 120)
    private String currentLocation;

    @Column(name = "LINKEDIN_URL", length = 300)
    private String linkedinUrl;

    @Column(name = "GITHUB_URL", length = 300)
    private String githubUrl;

    @Column(name = "PORTFOLIO_URL", length = 300)
    private String portfolioUrl;

    @Column(name = "PREFERRED_ROLE", length = 120)
    private String preferredRole;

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
