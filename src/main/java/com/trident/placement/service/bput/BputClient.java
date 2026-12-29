package com.trident.placement.service.bput;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads results from the public BPUT results website. It either returns what BPUT answered or throws
 * BputException: a failed request is never mistaken for "no results".
 */
@Slf4j
@Component
class BputClient {

    /** One semester in one exam session. A backlog exam lists the old semester again in a later session. */
    record Exam(String semester, String session) {
    }

    /** Credits and points as BPUT gives them: labs have 1.5 credits, and a failed subject has 2 points. */
    record Subject(String code, String type, BigDecimal credits, BigDecimal points) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int ATTEMPTS = 3;

    private final RestClient http;
    private final Duration retryPause;

    @Autowired
    BputClient(@Value("${app.bput.base-url:https://results.bput.ac.in}") String baseUrl) {
        this(baseUrl, Duration.ofSeconds(1));
    }

    BputClient(String baseUrl, Duration retryPause) {
        this.retryPause = retryPause;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeader("User-Agent", "Mozilla/5.0").build();
    }

    /** The semesters with results in this session; empty when there are none (or the date of birth is wrong). */
    Set<Exam> exams(String regdno, String dob, String session) {
        JsonNode list = post("/student-results-list", Map.of("rollNo", regdno, "dob", dob, "session", session));
        if (!list.isArray()) throw BputException.unavailable();
        Set<Exam> exams = new LinkedHashSet<>(); // BPUT sometimes lists a semester twice
        for (JsonNode n : list) {
            String examSession = text(n, "examSession");
            exams.add(new Exam(text(n, "semId"), examSession == null ? session : examSession));
        }
        return exams;
    }

    List<Subject> subjects(String regdno, Exam exam) {
        JsonNode answer = post("/student-results-subjects-list",
                Map.of("semid", String.valueOf(exam.semester()), "rollNo", regdno, "session", exam.session()));
        String where = "semester " + exam.semester() + ", " + exam.session();
        JsonNode grades = answer.get("grades");
        if (grades == null || !grades.isArray() || grades.isEmpty()) {
            throw BputException.student("BPUT did not give the subjects of " + where + ".");
        }
        List<Subject> subjects = new ArrayList<>();
        BigDecimal credits = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode g : grades) {
            Subject s = new Subject(text(g, "subjectCODE"), text(g, "subjectTP"), number(g, "subjectCredits"), number(g, "points"));
            if (s.code() == null || s.credits() == null || s.points() == null) {
                throw BputException.student("BPUT's results of " + where + " are incomplete.");
            }
            subjects.add(s);
            credits = credits.add(s.credits());
            total = total.add(s.credits().multiply(s.points()));
        }
        // BPUT sends its own totals (it spells credits "cretits"). A difference means we misread something.
        JsonNode official = answer.get("sgpadetails");
        BigDecimal officialCredits = official == null ? null : number(official, "cretits");
        BigDecimal officialTotal = official == null ? null : number(official, "totalGradePoints");
        if (officialCredits != null && officialTotal != null
                && (credits.compareTo(officialCredits) != 0 || total.compareTo(officialTotal) != 0)) {
            log.warn("BPUT totals differ for {} ({}): {}/{} instead of {}/{}", regdno, where, total, credits, officialTotal, officialCredits);
            throw BputException.student("BPUT's results of " + where + " do not add up to BPUT's own total.");
        }
        return subjects;
    }

    private JsonNode post(String path, Map<String, String> query) {
        for (int attempt = 1; ; attempt++) {
            String problem;
            try {
                // BPUT takes everything in the address, but refuses a POST without a body.
                Answer a = http.post().uri(b -> {
                            b.path(path);
                            query.keySet().forEach(k -> b.queryParam(k, "{" + k + "}"));
                            return b.build(query);
                        }).contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).body("{}")
                        .exchange((request, response) -> new Answer(response.getStatusCode(),
                                new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
                if (a.status().is2xxSuccessful()) return JSON.readTree(a.body());
                problem = "HTTP " + a.status().value();
            } catch (JacksonException e) {
                problem = "unreadable answer";
            } catch (RestClientException e) { // its message holds the address, with the date of birth
                problem = (e.getCause() == null ? e : e.getCause()).getClass().getSimpleName();
            }
            log.warn("BPUT {} attempt {}: {}", path, attempt, problem);
            if (attempt == ATTEMPTS || Thread.currentThread().isInterrupted()) throw BputException.unavailable();
            try {
                Thread.sleep(retryPause.toMillis() * attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw BputException.unavailable();
            }
        }
    }

    private record Answer(HttpStatusCode status, String body) {
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() || v.asString().isBlank() ? null : v.asString().trim();
    }

    private static BigDecimal number(JsonNode n, String field) {
        String v = text(n, field);
        try {
            return v == null ? null : new BigDecimal(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
