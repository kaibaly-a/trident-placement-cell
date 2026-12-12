package com.trident.placement.dto.tpo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One row of the TPO "Unplaced Students" tracker.
 *
 * Deliberately limited to what a TPO needs to follow up with a student.
 * Sensitive identifiers (Aadhaar, religion, DOB, payment mode) are NOT included.
 *
 * status:
 *   NOT_APPLIED  - has not applied to any drive
 *   IN_PROCESS   - has at least one APPLIED / SHORTLISTED application
 *   ALL_REJECTED - applied, but every application was rejected
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UnplacedStudentDTO {
    private String regdno;
    private String name;
    private String email;
    private String phone;
    private String branch;
    private String course;
    private Double cgpa;
    private int totalApplications;
    private int activeApplications;
    private int rejectedApplications;
    private String lastAppliedDate;   // ISO yyyy-MM-dd, null if never applied
    private String status;
}
