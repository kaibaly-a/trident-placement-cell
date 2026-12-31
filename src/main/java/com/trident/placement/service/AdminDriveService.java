package com.trident.placement.service;

import com.trident.placement.dto.admin.AdminDriveResponse;
import com.trident.placement.dto.admin.DriveCreateRequest;
import com.trident.placement.dto.admin.DriveUpdateRequest;
import com.trident.placement.dto.admin.EligibleStudentPreviewDTO;
import com.trident.placement.dto.admin.PublishDriveRequest;

import java.util.List;

public interface AdminDriveService {
    List<AdminDriveResponse> getAllDrivesWithCounts();

    /** status: ACTIVE (deadline today or later), CLOSED (deadline passed) or ALL. */
    List<AdminDriveResponse> getDrivesWithCounts(String status);

    /** The same for one passing-out batch; null = all batches. */
    List<AdminDriveResponse> getDrivesWithCounts(String status, Long passoutYear);
    AdminDriveResponse getDriveById(Long id);
    AdminDriveResponse createDrive(DriveCreateRequest request);
    AdminDriveResponse updateDrive(Long id, DriveUpdateRequest request);
    void deleteDrive(Long id);
    AdminDriveResponse toggleDriveStatus(Long id);
    
    List<EligibleStudentPreviewDTO> getEligibleStudentPreviews(Long driveId);
    
    AdminDriveResponse publishDrive(Long driveId, PublishDriveRequest request);
}