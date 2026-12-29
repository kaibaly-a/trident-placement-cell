package com.trident.placement.dto.student;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class StudentNotificationDTO {
    /** Table letter and row id, e.g. R12 or N5 */
    private String id;
    /** RESULT, or a StudentNotification.Type */
    private String type;
    private Long driveId;
    private String driveName;
    /** Round name and PASSED / FAILED, only for RESULT */
    private String roundName;
    private String status;
    /** What changed, only for DRIVE_UPDATED */
    private String detail;
    private String sentAt;
    private boolean read;
}
