package com.trident.placement.service.sms;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Twispire's JSON API: POST {base-url}/fe/api/v1/message, one recipient per request.
 * Not their /send link: that puts the password and phone number in the address, which servers log.
 */
@Component
class TwispireSmsProvider implements SmsProvider {

    private static final String PATH = "/fe/api/v1/message";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SmsSettings settings;
    private final RestClient http;

    TwispireSmsProvider(SmsSettings settings) {
        this.settings = settings;
        // Certificates are checked and redirects are not followed (both are the JDK's defaults).
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public String name() {
        return "twispire";
    }

    @Override
    public List<String> problems(List<SmsTemplate> templates) {
        List<String> wrong = new ArrayList<>();
        if (!settings.getBaseUrl().matches("https://[A-Za-z0-9.-]+(:\\d+)?/?")) wrong.add("app.sms.base-url (https://domain)");
        if (settings.getUsername().isBlank()) wrong.add("app.sms.username");
        if (settings.getPassword().isBlank()) wrong.add("app.sms.password");
        if (!settings.getSender().matches("[A-Za-z0-9]{6}")) wrong.add("app.sms.sender (6 letters or digits)");
        if (!settings.getPrincipalEntityId().matches("(\\d{12,19})?")) wrong.add("app.sms.principal-entity-id (12 to 19 digits)");
        for (SmsTemplate t : templates) {
            if (!settings.contentIdOf(t).matches("\\d{4,19}")) wrong.add("app.sms.content-id." + t.key() + " (4 to 19 digits)");
        }
        return wrong;
    }

    @Override
    public Result send(Message m) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("dltContentId", settings.contentIdOf(m.template()));
        if (!settings.getPrincipalEntityId().isBlank()) extra.put("dltPrincipalEntityId", settings.getPrincipalEntityId());
        String body = JSON.writeValueAsString(Map.of(
                "extra", extra,
                "message", Map.of("recipient", m.phone(), "text", m.text()),
                "sender", settings.getSender(),
                "unicode", false));
        try {
            return http.post().uri(settings.getBaseUrl().replaceAll("/$", "") + PATH)
                    .headers(h -> h.setBasicAuth(settings.getUsername(), settings.getPassword(), StandardCharsets.UTF_8))
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).body(body)
                    .exchange((request, response) -> read(response.getStatusCode().value(),
                            new String(response.getBody().readNBytes(20_000), StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            // Only the kind of error: its message can hold the request.
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return new Result(State.UNKNOWN, null, null, "No answer: " + cause.getClass().getSimpleName());
        }
    }

    static Result read(int http, String body) {
        JsonNode json;
        try {
            json = JSON.readTree(body);
        } catch (JacksonException e) {
            json = null;
        }
        if (json == null || !json.isObject()) {
            boolean refused = http >= 300 && http < 500;
            return new Result(refused ? State.REJECTED : State.UNKNOWN, null, null, "HTTP " + http + " without a readable answer");
        }
        String id = text(json, "transactionId");
        String state = text(json, "state");
        String description = text(json, "description");
        String response = String.join(" ", "HTTP " + http, state == null ? "" : state,
                text(json, "statusCode") == null ? "" : text(json, "statusCode"), description == null ? "" : description)
                .replaceAll(" +", " ").trim();
        if (http < 300 && "SUBMIT_ACCEPTED".equals(state)) {
            JsonNode parts = json.get("pdu");
            return new Result(State.ACCEPTED, id, parts != null && parts.isNumber() ? parts.asInt() : null, response);
        }
        if (http >= 500) return new Result(State.UNKNOWN, id, null, response);
        boolean number = description != null && description.toLowerCase().contains("msisdn");
        return new Result(number ? State.BAD_NUMBER : State.REJECTED, id, null, response);
    }

    private static String text(JsonNode json, String field) {
        JsonNode v = json.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
