package com.trident.placement.service;

import com.trident.placement.dto.admin.BulkShortlistNotifyRequest;
import com.trident.placement.entity.*;
import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.enums.ShortlistStatus;
import com.trident.placement.repository.*;
import com.trident.placement.service.sms.SmsEvent;
import com.trident.placement.service.sms.SmsNotifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** What students are told about their results. */
class ShortlistNotificationTest {

    private final RoundShortlistRepository rounds = mock(RoundShortlistRepository.class);
    private final ShortlistNotificationRepository notifications = mock(ShortlistNotificationRepository.class);
    private final AdminApplicationRepository applications = mock(AdminApplicationRepository.class);
    private final AdminDriveRepository drives = mock(AdminDriveRepository.class);
    private final DriveJDRepository jds = mock(DriveJDRepository.class);
    private final SmsNotifier sms = mock(SmsNotifier.class);
    private final ShortlistServiceImpl service = new ShortlistServiceImpl(rounds, notifications, applications, drives,
            mock(StudentRepository.class), jds, mock(AdminRepository.class), null, sms);

    private final Application app = new Application();
    private final RoundShortlist result = new RoundShortlist();

    @BeforeEach
    void setUp() {
        Drive drive = new Drive();
        drive.setId(1L);
        drive.setCompanyName("Example");
        drive.setRole("Role");
        app.setId(7L);
        app.setRegdno("R7");
        app.setDrive(drive);
        app.setStatus(ApplicationStatus.SHORTLISTED);
        DriveJDSelectionStep step = new DriveJDSelectionStep();
        step.setDescription("Aptitude");
        step.setEliminationRound(true);
        DriveJD jd = new DriveJD();
        jd.setSelectionSteps(new java.util.ArrayList<>(List.of(step)));
        when(drives.findById(1L)).thenReturn(Optional.of(drive));
        when(jds.findByDriveIdWithSteps(1L)).thenReturn(Optional.of(jd));
        when(applications.findById(7L)).thenReturn(Optional.of(app));
        when(rounds.findByApplicationIdAndRound(7L, "APTITUDE")).thenReturn(Optional.of(result));
    }

    private ShortlistNotification told(String round, ShortlistStatus status) {
        return ShortlistNotification.builder().id(9L).application(app).round(round).statusNotified(status).build();
    }

    private int send(ShortlistStatus status, ShortlistNotification... newestFirst) {
        result.setStatus(status);
        when(notifications.findByApplicationId(7L)).thenReturn(List.of(newestFirst));
        BulkShortlistNotifyRequest request = new BulkShortlistNotifyRequest();
        request.setRoundName("Aptitude");
        request.setApplicationIds(List.of(7L));
        return service.sendBulkNotifications(1L, request).getNotificationsSent();
    }

    @Test
    void theSameResultIsNotSentTwice() {
        assertEquals(1, send(ShortlistStatus.PASSED));
        assertEquals(0, send(ShortlistStatus.PASSED, told("GD", ShortlistStatus.FAILED), told("APTITUDE", ShortlistStatus.PASSED)));
        verify(notifications, times(1)).save(any());
        verify(sms, times(1)).send(SmsEvent.ROUND_RESULT, 1L, "APTITUDE", List.of("R7"));
    }

    @Test
    void aCorrectedResultIsSentAgain() {
        assertEquals(1, send(ShortlistStatus.PASSED,
                told("APTITUDE", ShortlistStatus.FAILED), told("APTITUDE", ShortlistStatus.PASSED)));
    }
}
