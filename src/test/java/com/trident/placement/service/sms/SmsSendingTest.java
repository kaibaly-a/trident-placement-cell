package com.trident.placement.service.sms;

import com.sun.net.httpserver.HttpServer;
import com.trident.placement.entity.Drive;
import com.trident.placement.entity.Student;
import com.trident.placement.repository.DriveRepository;
import com.trident.placement.repository.StudentRepository;
import com.trident.placement.service.sms.SmsProvider.Result;
import com.trident.placement.service.sms.SmsProvider.State;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Sending, against a fake Twispire on this computer. Nothing leaves the machine. */
class SmsSendingTest {

    private static final String ACCEPTED = "{\"transactionId\":3341573,\"state\":\"SUBMIT_ACCEPTED\",\"description\":\"Message accepted successfully\",\"pdu\":1}";

    private final SmsSettings settings = new SmsSettings();
    private final SmsLog smsLog = mock(SmsLog.class);
    private final StudentRepository students = mock(StudentRepository.class);
    private final DriveRepository drives = mock(DriveRepository.class);
    private final TwispireSmsProvider twispire = new TwispireSmsProvider(settings);
    private final List<String> requests = new ArrayList<>();
    private String authorization;
    private HttpServer server;
    private int status = 200;
    private String answer = ACCEPTED;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/fe/api/v1/message", x -> {
            requests.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization = x.getRequestHeaders().getFirst("Authorization");
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        settings.setEnabled(true);
        settings.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        settings.setUsername("test-user");
        settings.setPassword("test-pass");
        settings.setSender("SENDER");
        settings.setPrincipalEntityId("123456789012");
        settings.setContentId(new HashMap<>(Map.of("tp2", "11111", "tp5", "55555")));
        settings.setMaxPerSecond(1000);

        Drive drive = new Drive();
        drive.setCompanyName("Example");
        drive.setRole("Developer");
        drive.setLastDate(LocalDate.of(2027, 1, 5));
        when(drives.findById(1L)).thenReturn(Optional.of(drive));
        when(students.findAllById(any())).thenAnswer(i -> {
            List<Student> found = new ArrayList<>();
            for (String r : i.<Iterable<String>>getArgument(0)) {
                Student s = new Student();
                s.setRegdno(r);
                s.setPhno(r.startsWith("NO") ? "12" : "9876543210");
                found.add(s);
            }
            return found;
        });
    }

    @AfterEach
    void stop() {
        server.stop(0);
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    /** The real provider without its https check, which a fake server on this computer cannot pass. */
    private SmsSender sender() {
        return new SmsSender(settings, List.of(new MockSmsProvider(), new SmsProvider() {
            public String name() { return "fake"; }
            public List<String> problems(List<SmsTemplate> t) { return List.of(); }
            public Result send(Message m) { return twispire.send(m); }
        }, twispire), smsLog, students, drives);
    }

    private static List<String> regdnos(int n) {
        return IntStream.range(0, n).mapToObj(i -> "R" + i).toList();
    }

    @Test
    void theDocumentedRequestIsSentAndTheAnswerKept() {
        settings.setProvider("fake");
        sender().send(SmsEvent.NEW_DRIVE, 1L, null, List.of("R1", "NO1"));
        assertEquals(1, requests.size());
        var json = tools.jackson.databind.json.JsonMapper.builder().build().readTree(requests.get(0));
        assertEquals("11111", json.at("/extra/dltContentId").asString());
        assertEquals("123456789012", json.at("/extra/dltPrincipalEntityId").asString());
        assertEquals("919876543210", json.at("/message/recipient").asString());
        assertEquals("Dear Student, You can apply to Example for Developer by 05 Jan 2027, please see placement notice. T&P TRIDENT",
                json.at("/message/text").asString());
        assertEquals("SENDER", json.at("/sender").asString());
        assertFalse(json.at("/unicode").asBoolean());
        assertEquals("Basic " + Base64.getEncoder().encodeToString("test-user:test-pass".getBytes()), authorization);

        verify(smsLog).queue(any(), eq(SmsEvent.NEW_DRIVE), eq(1L), eq(SmsTemplate.TP2),
                eq(List.of(new SmsLog.Row("R1", "3210", true), new SmsLog.Row("NO1", null, false))));
        verify(smsLog).sending(any(), eq("R1"));
        verify(smsLog).result(any(), eq("R1"), eq(new Result(State.ACCEPTED, "3341573", 1, "HTTP 200 SUBMIT_ACCEPTED Message accepted successfully")));
        verify(smsLog, never()).sending(any(), eq("NO1"));
    }

    @Test
    void answersAreUnderstood() {
        assertEquals(State.REJECTED, TwispireSmsProvider.read(200, "{\"statusCode\":2051,\"description\":\"Sender [x] doesn't exist\"}").state());
        assertEquals(State.BAD_NUMBER, TwispireSmsProvider.read(400, "{\"statusCode\":2054,\"description\":\"Invalid Msisdn [123] [IN]\"}").state());
        assertEquals(State.REJECTED, TwispireSmsProvider.read(401, "").state());
        assertEquals(State.REJECTED, TwispireSmsProvider.read(302, "<html>").state());
        assertEquals(State.UNKNOWN, TwispireSmsProvider.read(200, "<html>").state());
        assertEquals(State.UNKNOWN, TwispireSmsProvider.read(502, "{\"description\":\"x\"}").state());
        assertEquals("Invalid Msisdn [******] [IN]", SmsLog.hideNumbers("Invalid Msisdn [919876543210] [IN]"));
    }

    @Test
    void noAnswerIsUnknownAndNotTriedAgain() {
        server.stop(0);
        Result r = twispire.send(new SmsProvider.Message("919876543210", "x", SmsTemplate.TP2));
        assertEquals(State.UNKNOWN, r.state());
        assertFalse(r.response().contains("98765"), r.response());
        assertTrue(requests.isEmpty());
    }

    @Test
    void aBrokenAccountStopsTheBatchButBadNumbersDoNot() {
        settings.setProvider("fake");
        answer = "{\"statusCode\":6001,\"description\":\"Authentication failure\"}";
        sender().send(SmsEvent.NEW_DRIVE, 1L, null, regdnos(20));
        assertEquals(5, requests.size());
        verify(smsLog).stop(any(), any());

        requests.clear();
        answer = "{\"description\":\"Invalid Msisdn [919876543210] [IN]\"}";
        sender().send(SmsEvent.NEW_DRIVE, 1L, null, regdnos(20));
        assertEquals(20, requests.size());
    }

    @Test
    void nothingIsSentWithMissingSettingsMockModeOrAnEventTurnedOff() {
        settings.setProvider("twispire"); // the fake server is not https
        sender().send(SmsEvent.NEW_DRIVE, 1L, null, List.of("R1"));
        settings.setProvider("other");
        sender().send(SmsEvent.NEW_DRIVE, 1L, null, List.of("R1"));
        settings.setProvider("fake");
        settings.setTemplate(Map.of("new-drive", "off"));
        sender().send(SmsEvent.NEW_DRIVE, 1L, null, List.of("R1"));
        verifyNoInteractions(smsLog);

        settings.setProvider("mock");
        sender().send(SmsEvent.ROUND_RESULT, 1L, "HR", List.of("R1"));
        verify(smsLog).result(any(), eq("R1"), eq(new Result(State.MOCKED, null, null, null)));
        assertTrue(requests.isEmpty());
    }

    @Test
    void missingSettingsAreNamedWithoutTheirValues() {
        SmsSettings empty = new SmsSettings();
        empty.setPassword("secret");
        String problems = String.join(" ", new TwispireSmsProvider(empty).problems(List.of(SmsTemplate.TP5)));
        for (String name : List.of("base-url", "username", "sender", "content-id.tp5")) assertTrue(problems.contains(name), name);
        assertFalse(problems.contains("secret") || problems.contains("app.sms.password"));
        settings.setBaseUrl("https://sms.example.com");
        assertEquals(List.of(), twispire.problems(List.of(SmsTemplate.TP2, SmsTemplate.TP5)));
    }

    @Test
    void testModeTextsOnlyTheNamedStudents() {
        settings.setProvider("fake");
        settings.setOnlyRegdnos(List.of(" R3", ""));
        sender().send(SmsEvent.NEW_DRIVE, 1L, null, regdnos(10));
        assertEquals(1, requests.size());
        verify(smsLog).sending(any(), eq("R3"));
    }

    @Test
    void smsStartAfterTheChangeIsSavedAsOneBatchAndNeverFailTheCaller() {
        SmsSender sender = mock(SmsSender.class);
        SmsNotifier notifier = new SmsNotifier(settings, sender, Runnable::run);
        TransactionSynchronizationManager.initSynchronization();
        notifier.send(SmsEvent.ROUND_RESULT, 1L, "HR", List.of("R1"));
        notifier.send(SmsEvent.ROUND_RESULT, 1L, "HR", List.of("R2"));
        verifyNoInteractions(sender); // and never, if the change is rolled back
        doThrow(new IllegalStateException("table missing")).when(sender).send(any(), any(), any(), any());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(sender, times(1)).send(SmsEvent.ROUND_RESULT, 1L, "HR", List.of("R1", "R2"));

        settings.setEnabled(false);
        TransactionSynchronizationManager.clearSynchronization();
        notifier.send(SmsEvent.NEW_DRIVE, 1L, List.of("R1"));
        verifyNoMoreInteractions(sender);
    }
}
