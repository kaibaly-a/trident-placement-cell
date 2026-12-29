package com.trident.placement.service.sms;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** app.sms.* - see application.properties.example. No toString: this holds the password. */
@Getter
@Setter
@Component
@ConfigurationProperties("app.sms")
class SmsSettings {

    private boolean enabled = false;
    private String provider = "mock";
    /** For the first real test: only these students are texted. Empty = everyone. */
    private List<String> onlyRegdnos = List.of();
    private int maxPerSecond = 5;

    private String baseUrl = "";
    private String username = "";
    private String password = "";
    private String sender = "";
    private String principalEntityId = "";
    /** Template (tp2) to DLT Content ID. */
    private Map<String, String> contentId = new HashMap<>();
    /** Event (new-drive) to template (tp2), or "off". */
    private Map<String, String> template = new HashMap<>();

    /** The template for an event; empty when the event is turned off. */
    Optional<SmsTemplate> templateFor(SmsEvent event) {
        String value = template.getOrDefault(event.key(), "").trim();
        if (value.isEmpty()) return Optional.of(event.usual);
        if (value.equalsIgnoreCase("off")) return Optional.empty();
        for (SmsTemplate t : SmsTemplate.values()) if (t.name().equalsIgnoreCase(value)) return Optional.of(t);
        throw new IllegalStateException("app.sms.template." + event.key() + " must be tp2, tp3, tp5 or off");
    }

    String contentIdOf(SmsTemplate t) {
        return contentId.getOrDefault(t.key(), "").trim();
    }
}
