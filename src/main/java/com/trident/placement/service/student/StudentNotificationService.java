package com.trident.placement.service.student;

import com.trident.placement.dto.student.StudentNotificationDTO;
import com.trident.placement.dto.student.StudentNotificationResponse;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.StudentNotification;
import com.trident.placement.entity.StudentNotification.Type;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.ShortlistNotificationRepository;
import com.trident.placement.repository.StudentNotificationRepository;
import com.trident.placement.service.sms.SmsEvent;
import com.trident.placement.service.sms.SmsNotifier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A student's in-app notifications: results (SHORTLIST_NOTIFICATIONS, written by ShortlistServiceImpl)
 * and drive, offer and offer-letter messages (STUDENT_NOTIFICATION, written here).
 * Sending joins the caller's transaction, so nobody is told about a change that was not saved.
 * The same students get an SMS when SMS is turned on (service/sms); that never affects the in-app message.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StudentNotificationService {

    /** Ids from the two tables overlap, so the public id says which table it is from. */
    private static final char RESULT = 'R';
    private static final char MESSAGE = 'N';
    private static final int IN_LIMIT = 900;

    private final ShortlistNotificationRepository results;
    private final StudentNotificationRepository messages;
    private final SmsNotifier sms;

    // ── send ─────────────────────────────────────────────────────────────────

    /** Tells students on the drive's list about it. Anyone already told is skipped. */
    @Transactional
    public void driveAvailable(Long driveId, Collection<String> regdnos) {
        List<String> all = List.copyOf(regdnos);
        LocalDateTime now = LocalDateTime.now();
        int sent = 0;
        Set<String> told = new HashSet<>();
        for (int i = 0; i < all.size(); i += IN_LIMIT) {
            List<String> part = all.subList(i, Math.min(i + IN_LIMIT, all.size()));
            if (sms.isOn()) told.addAll(messages.findTold(driveId, part));
            sent += messages.insertForDrive(driveId, part, now);
        }
        sms.send(SmsEvent.NEW_DRIVE, driveId, all.stream().filter(r -> !told.contains(r)).toList());
        log.info("Drive {}: {} of {} students notified", driveId, sent, all.size());
    }

    /** Tells students what changed in a drive. @return how many were told */
    @Transactional
    public int driveUpdated(Long driveId, Collection<String> regdnos, String detail) {
        List<String> all = List.copyOf(regdnos);
        LocalDateTime now = LocalDateTime.now();
        int sent = 0;
        for (int i = 0; i < all.size(); i += IN_LIMIT) {
            sent += messages.insertDriveUpdated(driveId, all.subList(i, Math.min(i + IN_LIMIT, all.size())), detail, now);
        }
        sms.send(SmsEvent.DRIVE_UPDATED, driveId, all);
        return sent;
    }

    @Transactional
    public void send(String regdno, Type type, Drive drive) {
        messages.save(StudentNotification.builder().regdno(regdno).type(type).drive(drive)
                .createdAt(LocalDateTime.now()).build());
        // A verified letter needs nothing from the student, so it is not worth an SMS.
        if (type != Type.LETTER_VERIFIED) sms.send(SmsEvent.OFFER_UPDATE, drive.getId(), List.of(regdno));
    }

    // ── read ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public StudentNotificationResponse list(String regdno, int rawPage, int rawSize) {
        List<StudentNotificationDTO> all = new ArrayList<>();
        results.findByApplication_Regdno(regdno).forEach(n -> all.add(
                row(RESULT, n.getId(), "RESULT", n.getApplication().getDrive(), n.getSentAt(), n.getReadAt())
                        .roundName(n.getRound()).status(n.getStatusNotified().name()).build()));
        messages.findWithDrive(regdno).forEach(n -> all.add(
                row(MESSAGE, n.getId(), n.getType().name(), n.getDrive(), n.getCreatedAt(), n.getReadAt()).detail(n.getDetail()).build()));
        all.sort(Comparator.comparing(StudentNotificationDTO::getSentAt).reversed());

        int page = Math.max(rawPage, 0);
        int size = Math.min(Math.max(rawSize, 1), 100);
        int from = (int) Math.min((long) page * size, all.size());
        return StudentNotificationResponse.builder()
                .data(all.subList(from, Math.min(from + size, all.size())))
                .total(all.size()).page(page).pageSize(size).build();
    }

    @Transactional(readOnly = true)
    public long unread(String regdno) {
        return results.countUnread(regdno) + messages.countByRegdnoAndReadAtIsNull(regdno);
    }

    /** Marks one of the student's own notifications as read; returns how many are still unread. */
    @Transactional
    public long markRead(String regdno, String key) {
        long id = idOf(key);
        LocalDateTime now = LocalDateTime.now();
        if (key.charAt(0) == RESULT) {
            var n = results.findOwned(id, regdno).orElseThrow(StudentNotificationService::notFound);
            if (n.getReadAt() == null) {
                n.setReadAt(now);
                results.saveAndFlush(n);
            }
        } else {
            var n = messages.findByIdAndRegdno(id, regdno).orElseThrow(StudentNotificationService::notFound);
            if (n.getReadAt() == null) {
                n.setReadAt(now);
                messages.saveAndFlush(n);
            }
        }
        return unread(regdno);
    }

    @Transactional
    public long markAllRead(String regdno) {
        LocalDateTime now = LocalDateTime.now();
        results.markAllRead(regdno, now);
        messages.markAllRead(regdno, now);
        return unread(regdno);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static StudentNotificationDTO.StudentNotificationDTOBuilder row(
            char table, Long id, String type, Drive d, LocalDateTime at, LocalDateTime readAt) {
        return StudentNotificationDTO.builder()
                .id(table + String.valueOf(id)).type(type)
                .driveId(d.getId()).driveName(d.getCompanyName() + " - " + d.getRole())
                .sentAt(at == null ? "" : at.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).read(readAt != null);
    }

    private static long idOf(String key) {
        if (key == null || !key.matches("[" + RESULT + MESSAGE + "]\\d{1,18}")) throw notFound();
        return Long.parseLong(key.substring(1));
    }

    private static ApiException notFound() {
        return ApiException.notFound("Notification not found.");
    }
}
