package com.trident.placement.service.sms;

import com.trident.placement.entity.Drive;
import com.trident.placement.entity.Student;
import com.trident.placement.repository.DriveRepository;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.sms.SmsProvider.Result;
import com.trident.placement.service.sms.SmsProvider.State;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;

/** Sends one text to a list of students, one after another. Runs in the background; see SmsNotifier. */
@Slf4j
@Component
@RequiredArgsConstructor
class SmsSender {

    private static final int IN_LIMIT = 900;
    /** So many failures in a row mean the account or the service has a problem, not the students' numbers. */
    private static final int STOP_AFTER = 5;

    private final SmsSettings settings;
    private final List<SmsProvider> providers;
    private final SmsLog smsLog;
    private final StudentRepository students;
    private final DriveRepository drives;

    void send(SmsEvent event, Long driveId, String round, Collection<String> regdnos) {
        SmsTemplate template = settings.templateFor(event).orElse(null);
        if (template == null) return; // turned off for this event
        SmsProvider provider = providers.stream().filter(p -> p.name().equalsIgnoreCase(settings.getProvider().trim())).findFirst().orElse(null);
        List<String> problems = provider == null ? List.of("app.sms.provider (mock or twispire)") : provider.problems(List.of(template));
        if (!problems.isEmpty()) {
            log.error("SMS not sent ({}, drive {}): missing or wrong settings: {}", event, driveId, String.join(", ", problems));
            return;
        }
        Drive drive = drives.findById(driveId).orElse(null);
        if (drive == null) return; // deleted meanwhile
        String text = template.fill(SmsText.variables(event, drive, round));

        Map<String, String> phones = phones(allowed(regdnos));
        if (phones.isEmpty()) return;
        String batch = UUID.randomUUID().toString();
        smsLog.queue(batch, event, driveId, template, phones.entrySet().stream().map(e -> new SmsLog.Row(e.getKey(),
                e.getValue() == null ? null : e.getValue().substring(e.getValue().length() - 4), e.getValue() != null)).toList());
        log.info("SMS batch {} ({}, drive {}, {}): {} students, text: {}", batch, event, driveId, provider.name(), phones.size(), text);
        deliver(provider, batch, template, text, phones);
    }

    private void deliver(SmsProvider provider, String batch, SmsTemplate template, String text, Map<String, String> phones) {
        Map<State, Integer> count = new EnumMap<>(State.class);
        long pause = 1000L / Math.max(1, settings.getMaxPerSecond());
        int failedInARow = 0;
        for (var e : phones.entrySet()) {
            if (e.getValue() == null) continue;
            smsLog.sending(batch, e.getKey());
            Result r = provider.send(new SmsProvider.Message(e.getValue(), text, template));
            smsLog.result(batch, e.getKey(), r);
            count.merge(r.state(), 1, Integer::sum);

            boolean failed = r.state() == State.REJECTED || r.state() == State.UNKNOWN;
            failedInARow = failed ? failedInARow + 1 : 0;
            if (failedInARow == STOP_AFTER) {
                int left = smsLog.stop(batch, "Stopped after " + STOP_AFTER + " failures in a row");
                log.error("SMS batch {} stopped after {} failures in a row, {} students not texted. Last answer: {}",
                        batch, STOP_AFTER, left, SmsLog.hideNumbers(r.response()));
                break;
            }
            if (r.state() == State.MOCKED) continue;
            try {
                Thread.sleep(pause);
            } catch (InterruptedException stop) { // the backend is shutting down
                Thread.currentThread().interrupt();
                smsLog.stop(batch, "Backend stopped");
                break;
            }
        }
        log.info("SMS batch {} finished: {}", batch, count);
    }

    private List<String> allowed(Collection<String> regdnos) {
        Set<String> only = new HashSet<>();
        settings.getOnlyRegdnos().forEach(r -> { if (!r.isBlank()) only.add(r.trim()); });
        if (only.isEmpty()) return List.copyOf(new LinkedHashSet<>(regdnos));
        List<String> kept = regdnos.stream().distinct().filter(only::contains).toList();
        log.info("SMS test mode (app.sms.only-regdnos): {} of {} students", kept.size(), regdnos.size());
        return kept;
    }

    /** Registration number to phone; null when the student has no usable number. */
    private Map<String, String> phones(List<String> regdnos) {
        Map<String, String> phones = new LinkedHashMap<>();
        for (int i = 0; i < regdnos.size(); i += IN_LIMIT) {
            for (Student s : students.findAllById(regdnos.subList(i, Math.min(i + IN_LIMIT, regdnos.size())))) {
                phones.put(s.getRegdno(), phone(s.getPhno()));
            }
        }
        return phones;
    }

    /** The first Indian mobile number in the ERP field, as 91XXXXXXXXXX. Unclear numbers are not guessed. */
    static String phone(String raw) {
        if (raw == null) return null;
        for (String part : raw.split("[,;/]")) {
            String digits = part.replaceAll("[\\s()+.-]", "");
            if (digits.matches("(0|91)?[6-9]\\d{9}")) return "91" + digits.substring(digits.length() - 10);
        }
        return null;
    }
}
