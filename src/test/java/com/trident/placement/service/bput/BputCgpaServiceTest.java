package com.trident.placement.service.bput;

import com.sun.net.httpserver.HttpServer;
import com.trident.placement.service.SessionCalculator;
import com.trident.placement.service.bput.BputClient.Subject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Against a fake BPUT website on this computer, with made-up results in BPUT's real format. */
class BputCgpaServiceTest {

    /** The address asked for to {status, body}. */
    private final Map<String, Object[]> answers = new ConcurrentHashMap<>();
    private final AtomicInteger failFirst = new AtomicInteger();
    private final AtomicInteger requests = new AtomicInteger();
    private volatile String lastBody;
    private HttpServer server;
    private BputCgpaService service;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", x -> {
            requests.incrementAndGet();
            lastBody = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> q = new ConcurrentHashMap<>();
            for (String kv : x.getRequestURI().getRawQuery().split("&")) {
                q.put(kv.split("=")[0], URLDecoder.decode(kv.split("=")[1], StandardCharsets.UTF_8));
            }
            boolean list = x.getRequestURI().getPath().equals("/student-results-list");
            Object[] a = answers.getOrDefault((list ? "" : q.get("semid") + "@") + q.get("session"), new Object[]{200, "[]"});
            if (failFirst.getAndDecrement() > 0) a = new Object[]{503, "busy"};
            byte[] b = a[1].toString().getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders((int) a[0], b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        service = service("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        service.close();
        server.stop(0);
    }

    private static BputCgpaService service(String url) {
        return new BputCgpaService(new BputClient(url, Duration.ofMillis(1)), 5);
    }

    private void listed(String session, String... semesters) {
        StringBuilder b = new StringBuilder();
        for (String s : semesters) {
            b.append(b.isEmpty() ? "" : ",").append("{\"semId\":\"").append(s).append("\",\"examSession\":\"").append(session).append("\"}");
        }
        answers.put(session, new Object[]{200, "[" + b + "]"});
    }

    /** subjects: code, credits, grade, points */
    private void result(String semester, String session, String credits, String total, String... subjects) {
        StringBuilder b = new StringBuilder();
        for (String s : subjects) {
            String[] f = s.split(" ");
            b.append(b.isEmpty() ? "" : ",").append(String.format(
                    "{\"subjectCODE\":\"%s\",\"subjectTP\":\"T\",\"subjectCredits\":%s,\"grade\":\"%s\",\"points\":%s}", f[0], f[1], f[2], f[3]));
        }
        answers.put(semester + "@" + session, new Object[]{200, "{\"grades\":[" + b + "],\"sgpadetails\":{\"cretits\":" + credits
                + ",\"totalGradePoints\":" + total + ",\"sgpa\":\"0\"}}"});
    }

    private BigDecimal cgpa() {
        return service.cgpa("REG1", "2005-01-02", 2023);
    }

    @Test
    void aClearedBacklogReplacesTheFailedAttemptAndHalfCreditsCount() {
        listed("Odd-(2023-24)", "1", "1"); // listed twice, as BPUT does
        result("1", "Odd-(2023-24)", "4.5", "21", "MATH 3 F(Ex) 2", "LAB 1.5 O 10");
        listed("Odd-(2024-25)", "1");
        result("1", "Odd-(2024-25)", "3", "21", "MATH 3 B 7");
        assertEquals(new BigDecimal("8.00"), cgpa()); // (3x7 + 1.5x10) / 4.5
        assertEquals("{}", lastBody); // BPUT refuses a request without a body
    }

    @Test
    void aSubjectNotYetClearedCountsWithBputsPoints() {
        Subject fail = new Subject("A", "T", BigDecimal.valueOf(3), BigDecimal.valueOf(2));
        Subject absent = new Subject("A", "T", BigDecimal.valueOf(3), BigDecimal.ZERO);
        Subject good = new Subject("B", "T", BigDecimal.valueOf(3), BigDecimal.valueOf(9));
        assertEquals(new BigDecimal("5.50"), BputCgpaService.calculate(List.of(List.of(good, fail), List.of(absent))));
        assertThrows(BputException.class, () -> BputCgpaService.calculate(List.of(List.of(absent)))); // never a CGPA of 0
    }

    @Test
    void oneSemesterThatCannotBeReadMeansNoCgpaAtAll() {
        listed("Odd-(2023-24)", "1");
        result("1", "Odd-(2023-24)", "3", "30", "A 3 O 10");
        listed("Even-(2023-24)", "2");
        for (Object[] bad : List.of(new Object[]{500, "x"}, new Object[]{200, "<html>"}, new Object[]{404, ""})) {
            answers.put("2@Even-(2023-24)", bad);
            assertTrue(assertThrows(BputException.class, this::cgpa).isUnavailable());
        }
        answers.put("2@Even-(2023-24)", new Object[]{200, "{\"grades\":[]}"});
        BputException e = assertThrows(BputException.class, this::cgpa);
        assertFalse(e.isUnavailable());
        assertTrue(e.getMessage().contains("semester 2, Even-(2023-24)"));
        result("2", "Even-(2023-24)", "3", "27", "B 3 A 8"); // BPUT's total says otherwise
        assertTrue(assertThrows(BputException.class, this::cgpa).getMessage().contains("do not add up"));
        result("2", "Even-(2023-24)", "3", "24", "B 3 A 8");
        assertEquals(new BigDecimal("9.00"), cgpa());
    }

    @Test
    void noResultsAndAWebsiteThatIsDownAreDifferent() {
        BputException none = assertThrows(BputException.class, this::cgpa);
        assertFalse(none.isUnavailable());
        assertTrue(none.getMessage().contains("no results"));
        server.stop(0);
        BputException down = assertThrows(BputException.class, this::cgpa);
        assertTrue(down.isUnavailable());
        assertFalse(down.getMessage().contains("2005"));
    }

    @Test
    void aShortProblemIsTriedAgain() {
        listed("Odd-(2023-24)", "1");
        result("1", "Odd-(2023-24)", "3", "30", "A 3 O 10");
        failFirst.set(2);
        assertEquals(new BigDecimal("10.00"), cgpa());
    }

    @Test
    void sessionsRunFromAdmissionUntilNow() {
        assertEquals(List.of("Odd-(2024-25)", "Even-(2024-25)", "Odd-(2025-26)"), BputCgpaService.sessions(2024, LocalDate.of(2025, 12, 29)));
        assertEquals(List.of("Odd-(2024-25)", "Even-(2024-25)"), BputCgpaService.sessions(2024, LocalDate.of(2025, 6, 30)));
        assertEquals(14, BputCgpaService.sessions(1999, LocalDate.of(2026, 1, 1)).size());
        assertEquals("Odd-(1999-00)", BputCgpaService.sessions(1999, LocalDate.of(2026, 1, 1)).get(0));
        assertTrue(BputCgpaService.sessions(2027, LocalDate.of(2026, 1, 1)).isEmpty());
    }

    @Test
    void erpValuesAreReadOrRefusedButNeverGuessed() {
        SessionCalculator c = new SessionCalculator();
        assertEquals("2001-03-13", c.normalizeDob("13/03/2001"));
        assertEquals("2001-03-13", c.normalizeDob("13-MAR-01"));
        assertNull(c.normalizeDob("March 2001"));
        assertEquals(2023, c.admissionYear(" 2023 "));
        assertNull(c.admissionYear("2023-24"));
        assertNull(c.admissionYear(null));
    }
}
