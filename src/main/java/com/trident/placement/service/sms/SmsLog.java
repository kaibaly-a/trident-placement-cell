package com.trident.placement.service.sms;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

/**
 * SMS_MESSAGE: one row per student and SMS. Table: db/placement/V6__sms_message_create.sql
 * Plain JDBC, not an entity: the portal must also start, and work without SMS, before that script was run.
 */
@Component
@RequiredArgsConstructor
class SmsLog {

    record Row(String regdno, String phoneLast4, boolean usable) {
    }

    private final JdbcTemplate jdbc;

    void queue(String batchId, SmsEvent event, Long driveId, SmsTemplate template, List<Row> rows) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        jdbc.batchUpdate("INSERT INTO SMS_MESSAGE (BATCH_ID, REGDNO, EVENT, DRIVE_ID, TEMPLATE, PHONE_LAST4, STATUS, CREATED_AT) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", rows, 500, (ps, r) -> {
            ps.setString(1, batchId);
            ps.setString(2, r.regdno());
            ps.setString(3, event.name());
            ps.setLong(4, driveId);
            ps.setString(5, template.name());
            ps.setString(6, r.phoneLast4());
            ps.setString(7, r.usable() ? "QUEUED" : "NO_PHONE");
            ps.setTimestamp(8, now);
        });
    }

    /** Before the call, so a crash in the middle never looks like "not sent". */
    void sending(String batchId, String regdno) {
        jdbc.update("UPDATE SMS_MESSAGE SET STATUS = 'SENDING' WHERE BATCH_ID = ? AND REGDNO = ?", batchId, regdno);
    }

    void result(String batchId, String regdno, SmsProvider.Result r) {
        jdbc.update("UPDATE SMS_MESSAGE SET STATUS = ?, TRANSACTION_ID = ?, PARTS = ?, RESPONSE = ?, SUBMITTED_AT = ? WHERE BATCH_ID = ? AND REGDNO = ?",
                ps -> {
                    ps.setString(1, r.state().name());
                    ps.setString(2, cut(r.transactionId(), 60));
                    ps.setObject(3, r.parts(), java.sql.Types.NUMERIC);
                    ps.setString(4, cut(hideNumbers(r.response()), 300));
                    ps.setTimestamp(5, Timestamp.valueOf(LocalDateTime.now()));
                    ps.setString(6, batchId);
                    ps.setString(7, regdno);
                });
    }

    /** @return how many were left */
    int stop(String batchId, String reason) {
        return jdbc.update("UPDATE SMS_MESSAGE SET STATUS = 'NOT_SENT', RESPONSE = ? WHERE BATCH_ID = ? AND STATUS = 'QUEUED'",
                cut(reason, 300), batchId);
    }

    /** Providers repeat the phone number in some errors. */
    static String hideNumbers(String s) {
        return s == null ? null : s.replaceAll("\\d{6,}", "******");
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
