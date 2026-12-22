package com.trident.placement.dto.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * Body of POST /api/{admin|tpo}/drives/{driveId}/shortlist/final-result
 *
 * result:
 *   SELECTED     → application status APPROVED (only when every elimination round is PASSED)
 *   NOT_SELECTED → application status REJECTED (allowed at any stage)
 *   RESET        → undoes a final result (back to SHORTLISTED if any round was passed, else APPLIED)
 */
@Data
public class FinalResultRequest {

    @NotBlank(message = "result is required")
    private String result;

    @NotEmpty(message = "applicationIds must not be empty")
    private List<Long> applicationIds;

    private String remarks;

    /** Send the student an in-app notification of the decision (SELECTED / NOT_SELECTED only). */
    private boolean notify = true;
}
