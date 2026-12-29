package com.trident.placement.service.bput;

import com.trident.placement.service.bput.BputClient.Exam;
import com.trident.placement.service.bput.BputClient.Subject;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/**
 * Calculates a student's CGPA from all their BPUT results. Replaces the separate service on port 8081.
 *
 * All or nothing: if any semester cannot be read, it throws BputException and no CGPA is returned.
 * CGPA = sum of (credits x points) / sum of credits, each subject once with its best attempt, so a
 * cleared backlog replaces the failed attempt.
 */
@Slf4j
@Service
public class BputCgpaService {

    /** Looks for backlog results up to 7 years after admission. */
    private static final int MAX_YEARS = 7;

    private final BputClient client;
    /** All requests to BPUT go through these threads, so bulk and student refreshes together stay within the limit. */
    private final ExecutorService requests;

    @Autowired
    public BputCgpaService(BputClient client, @Value("${app.bput.max-parallel-requests:10}") int parallel) {
        this.client = client;
        this.requests = Executors.newFixedThreadPool(Math.max(1, parallel), r -> {
            Thread t = new Thread(r, "bput-request");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void close() {
        requests.shutdownNow();
    }

    /** @param dob yyyy-MM-dd */
    public BigDecimal cgpa(String regdno, String dob, int admissionYear) {
        Set<Exam> exams = new LinkedHashSet<>();
        all(sessions(admissionYear, LocalDate.now()).stream()
                .<Supplier<Set<Exam>>>map(s -> () -> client.exams(regdno, dob, s)).toList()).forEach(exams::addAll);
        if (exams.isEmpty()) {
            throw BputException.student("BPUT has no results for this registration number and date of birth.");
        }
        return calculate(all(exams.stream().<Supplier<List<Subject>>>map(e -> () -> client.subjects(regdno, e)).toList()));
    }

    static BigDecimal calculate(List<List<Subject>> results) {
        Map<String, Subject> best = new HashMap<>();
        results.forEach(r -> r.forEach(s -> best.merge(s.code() + "|" + s.type(), s,
                (a, b) -> b.points().compareTo(a.points()) >= 0 ? b : a)));
        BigDecimal credits = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        for (Subject s : best.values()) {
            credits = credits.add(s.credits());
            total = total.add(s.credits().multiply(s.points()));
        }
        BigDecimal cgpa = credits.signum() <= 0 ? BigDecimal.ZERO : total.divide(credits, 2, RoundingMode.HALF_UP);
        if (cgpa.signum() <= 0 || cgpa.compareTo(BigDecimal.TEN) > 0) {
            throw BputException.student("BPUT's results do not give a valid CGPA.");
        }
        return cgpa;
    }

    /**
     * Every exam session from admission until now: "Odd-(2023-24)" is July to December 2023 and
     * "Even-(2023-24)" January to June 2024. Goes on after the 4th year, for backlogs cleared later.
     */
    static List<String> sessions(int admissionYear, LocalDate today) {
        List<String> sessions = new ArrayList<>();
        for (int year = admissionYear; year < admissionYear + MAX_YEARS; year++) {
            String years = String.format("-(%d-%02d)", year, (year + 1) % 100);
            if (!today.isBefore(LocalDate.of(year, 7, 1))) sessions.add("Odd" + years);
            if (!today.isBefore(LocalDate.of(year + 1, 1, 1))) sessions.add("Even" + years);
        }
        return sessions;
    }

    /** Runs the requests together. The first failure cancels the rest. */
    private <T> List<T> all(List<Supplier<T>> work) {
        CompletionService<T> done = new ExecutorCompletionService<>(requests);
        List<Future<T>> futures = work.stream().map(w -> done.submit(w::get)).toList();
        try {
            List<T> results = new ArrayList<>();
            for (int i = 0; i < futures.size(); i++) results.add(done.take().get());
            return results;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof BputException b) throw b;
            log.error("Reading BPUT results failed", e.getCause());
            throw BputException.student("The BPUT results could not be read.");
        } catch (InterruptedException e) { // the student's refresh timed out
            Thread.currentThread().interrupt();
            throw BputException.unavailable();
        } finally {
            futures.forEach(f -> f.cancel(true));
        }
    }
}
