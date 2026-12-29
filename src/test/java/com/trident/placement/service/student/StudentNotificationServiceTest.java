package com.trident.placement.service.student;

import com.trident.placement.entity.*;
import com.trident.placement.entity.StudentNotification.Type;
import com.trident.placement.enums.ShortlistStatus;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.ShortlistNotificationRepository;
import com.trident.placement.repository.StudentNotificationRepository;
import com.trident.placement.service.sms.SmsEvent;
import com.trident.placement.service.sms.SmsNotifier;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StudentNotificationServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 10, 10, 0);
    private final ShortlistNotificationRepository results = mock(ShortlistNotificationRepository.class);
    private final StudentNotificationRepository messages = mock(StudentNotificationRepository.class);
    private final SmsNotifier sms = mock(SmsNotifier.class);
    private final StudentNotificationService service = new StudentNotificationService(results, messages, sms);
    private final Drive drive = new Drive();

    private ShortlistNotification result(LocalDateTime at) {
        drive.setId(3L);
        drive.setCompanyName("Example");
        drive.setRole("Role");
        Application app = new Application();
        app.setDrive(drive);
        return ShortlistNotification.builder().id(5L).application(app).round("GD").statusNotified(ShortlistStatus.PASSED).sentAt(at).build();
    }

    private StudentNotification message(Type type, LocalDateTime at) {
        return StudentNotification.builder().id(5L).regdno("R1").type(type).drive(drive).createdAt(at).build();
    }

    @Test
    void bothSourcesAreListedNewestFirstWithDistinctIds() {
        ShortlistNotification read = result(NOW.minusDays(1));
        read.setReadAt(NOW);
        when(results.findByApplication_Regdno("R1")).thenReturn(List.of(read));
        when(messages.findWithDrive("R1")).thenReturn(List.of(message(Type.DRIVE_PUBLISHED, NOW.minusDays(2)), message(Type.OFFER_SENT, NOW)));
        var r = service.list("R1", 0, 10);
        assertEquals(List.of("OFFER_SENT", "RESULT", "DRIVE_PUBLISHED"), r.getData().stream().map(n -> n.getType()).toList());
        assertEquals(List.of("N5", "R5", "N5"), r.getData().stream().map(n -> n.getId()).toList());
        assertTrue(r.getData().get(1).isRead());
        assertFalse(r.getData().get(0).isRead());
        assertEquals(1, service.list("R1", -1, 0).getData().size());
        assertTrue(service.list("R1", Integer.MAX_VALUE, 100).getData().isEmpty());
    }

    @Test
    void readingIsSavedOnceInTheRightTableAndOnlyForTheOwner() {
        ShortlistNotification r = result(NOW);
        StudentNotification m = message(Type.OFFER_SENT, NOW);
        when(results.findOwned(5L, "R1")).thenReturn(Optional.of(r));
        when(messages.findByIdAndRegdno(5L, "R1")).thenReturn(Optional.of(m));
        when(results.countUnread("R1")).thenReturn(1L);
        when(messages.countByRegdnoAndReadAtIsNull("R1")).thenReturn(2L);
        assertEquals(3, service.markRead("R1", "N5"));
        assertNotNull(m.getReadAt());
        assertNull(r.getReadAt());
        service.markRead("R1", "N5");
        verify(messages, times(1)).saveAndFlush(m);
        service.markRead("R1", "R5");
        assertNotNull(r.getReadAt());
        for (String bad : List.of("5", "X5", "N", "N5 ", "N99999999999999999999")) {
            assertThrows(ApiException.class, () -> service.markRead("R1", bad));
        }
        assertThrows(ApiException.class, () -> service.markRead("R2", "N5"));
        assertThrows(ApiException.class, () -> service.markRead("R2", "R5"));
    }

    @Test
    void largeDriveListsAreSplitForOracle() {
        service.driveAvailable(3L, IntStream.range(0, 2000).mapToObj(String::valueOf).toList());
        verify(messages, times(3)).insertForDrive(eq(3L), argThat(l -> l.size() <= 900), any());
        service.driveAvailable(3L, List.of());
        verifyNoMoreInteractions(messages);
    }

    @Test
    void onlyStudentsNotToldBeforeGetTheNewDriveSms() {
        when(sms.isOn()).thenReturn(true);
        when(messages.findTold(3L, List.of("R1", "R2"))).thenReturn(List.of("R1"));
        service.driveAvailable(3L, List.of("R1", "R2"));
        verify(sms).send(SmsEvent.NEW_DRIVE, 3L, List.of("R2"));
    }

    @Test
    void offerChangesAreTextedButAVerifiedLetterIsNot() {
        drive.setId(3L);
        service.send("R1", Type.LETTER_VERIFIED, drive);
        verify(sms, never()).send(any(), any(), any());
        service.send("R1", Type.OFFER_SENT, drive);
        verify(sms).send(SmsEvent.OFFER_UPDATE, 3L, List.of("R1"));
        verify(messages, times(2)).save(any());
    }
}
