package com.trident.placement.controller;

import com.trident.placement.dto.ApiResponse;
import com.trident.placement.dto.student.StudentNotificationResponse;
import com.trident.placement.service.student.CurrentStudentResolver;
import com.trident.placement.service.student.StudentNotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * The signed-in student's own notifications. The student comes from the validated token.
 *
 * GET /api/student/notifications?page=&pageSize=   -> newest first, pageSize up to 100
 * GET /api/student/notifications/unread-count
 * PUT /api/student/notifications/{id}/read
 * PUT /api/student/notifications/read-all
 */
@RestController
@RequestMapping("/api/student/notifications")
@RequiredArgsConstructor
public class StudentNotificationController {

    private final StudentNotificationService notifications;
    private final CurrentStudentResolver currentStudent;

    @GetMapping
    public ResponseEntity<StudentNotificationResponse> getNotifications(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int pageSize) {
        return ResponseEntity.ok(notifications.list(regdno(), page, pageSize));
    }

    @GetMapping("/unread-count")
    public ResponseEntity<ApiResponse<Map<String, Long>>> unreadCount() {
        return unread(notifications.unread(regdno()));
    }

    @PutMapping("/{id}/read")
    public ResponseEntity<ApiResponse<Map<String, Long>>> markRead(@PathVariable String id) {
        return unread(notifications.markRead(regdno(), id));
    }

    @PutMapping("/read-all")
    public ResponseEntity<ApiResponse<Map<String, Long>>> markAllRead() {
        return unread(notifications.markAllRead(regdno()));
    }

    private String regdno() {
        return currentStudent.require().getRegdno();
    }

    private static ResponseEntity<ApiResponse<Map<String, Long>>> unread(long count) {
        return ResponseEntity.ok(ApiResponse.ok(Map.of("unread", count)));
    }
}
