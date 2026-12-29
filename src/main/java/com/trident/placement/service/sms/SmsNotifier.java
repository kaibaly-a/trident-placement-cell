package com.trident.placement.service.sms;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;
import java.util.concurrent.Executor;

/**
 * Texts students about something they also got an in-app notification for.
 *
 * Nothing here can affect the caller: SMS start in the background after the change was saved, and every
 * problem is only logged. A change that is rolled back sends nothing.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SmsNotifier {

    private record What(SmsEvent event, Long driveId, String round) {
    }

    private final SmsSettings settings;
    private final SmsSender sender;
    private final Executor smsTaskExecutor; // the bean of this name in AsyncConfig

    public boolean isOn() {
        return settings.isEnabled();
    }

    public void send(SmsEvent event, Long driveId, Collection<String> regdnos) {
        send(event, driveId, null, regdnos);
    }

    /** @param round only for ROUND_RESULT */
    public void send(SmsEvent event, Long driveId, String round, Collection<String> regdnos) {
        if (!isOn() || regdnos.isEmpty()) return;
        What what = new What(event, driveId, round);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            start(what, List.copyOf(regdnos));
            return;
        }
        // Results are announced student by student: collect them, so that they go out as one batch.
        AfterCommit pending = TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(AfterCommit.class::isInstance).map(AfterCommit.class::cast).findFirst().orElseGet(() -> {
                    AfterCommit created = new AfterCommit();
                    TransactionSynchronizationManager.registerSynchronization(created);
                    return created;
                });
        pending.students.computeIfAbsent(what, k -> new LinkedHashSet<>()).addAll(regdnos);
    }

    private final class AfterCommit implements TransactionSynchronization {
        private final Map<What, Set<String>> students = new LinkedHashMap<>();

        @Override
        public void afterCommit() {
            students.forEach((what, regdnos) -> start(what, List.copyOf(regdnos)));
        }
    }

    private void start(What what, List<String> regdnos) {
        try {
            smsTaskExecutor.execute(() -> {
                try {
                    sender.send(what.event(), what.driveId(), what.round(), regdnos);
                } catch (Exception e) {
                    // Not the full error: database errors can repeat values such as a phone number.
                    log.error("SMS failed ({}, drive {}): {} {}", what.event(), what.driveId(), e.getClass().getSimpleName(),
                            SmsLog.hideNumbers(e.getMessage()));
                }
            });
        } catch (RuntimeException e) {
            log.error("SMS not started ({}, drive {}): {}", what.event(), what.driveId(), e.getClass().getSimpleName());
        }
    }
}
