package com.trident.placement.service.sms;

import com.trident.placement.entity.Drive;
import com.trident.placement.service.FinalResultRules;

import java.text.Normalizer;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** The words put in the four variables of a template. Results themselves are never texted. */
final class SmsText {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    private static final int MAX = SmsTemplate.MAX_VARIABLE;

    private SmsText() {
    }

    static List<String> variables(SmsEvent event, Drive drive, String round) {
        String company = plain(drive.getCompanyName(), "the company");
        String role = "for " + cut(plain(drive.getRole(), "the open role"), MAX - 4);
        return switch (event) {
            case NEW_DRIVE -> List.of("You can apply to", cut(company, MAX), role, "by " + drive.getLastDate().format(DATE));
            case DRIVE_UPDATED -> List.of("Drive details of", cut(company, MAX), role, "have changed");
            case ROUND_RESULT -> List.of("Your result for", cut(plain(roundName(round), "a round"), MAX),
                    "of " + cut(company, MAX - 9) + " drive", "is available");
            case OFFER_UPDATE -> List.of("There is an update", "on your offer from", cut(company, MAX), "in the placement portal");
        };
    }

    /** TECHNICAL_ROUND_1 is "Technical Round 1", HR stays "HR". */
    private static String roundName(String round) {
        if (round == null) return null;
        if (FinalResultRules.FINAL_ROUND.equals(round)) return "Final Selection";
        return Arrays.stream(round.split("[_\\s]+")).filter(w -> !w.isEmpty())
                .map(w -> w.length() <= 3 ? w : w.charAt(0) + w.substring(1).toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(" "));
    }

    /** Only characters every phone shows and that count once: others would need a Unicode SMS. */
    private static String plain(String value, String ifEmpty) {
        if (value == null) return ifEmpty;
        String s = value.replaceAll("[\\u2010-\\u2015]", "-").replaceAll("[\\u2018\\u2019`]", "'").replaceAll("[\\u201C\\u201D]", "\"")
                .replaceAll("[\\[{]", "(").replaceAll("[\\]}]", ")").replaceAll("[|\\\\]", "/");
        s = Normalizer.normalize(s, Normalizer.Form.NFKD).replaceAll("[\\s]+", " ").replaceAll("[^\\x20-\\x7E]|[~^]", "")
                .replaceAll(" +", " ").trim();
        return s.isEmpty() ? ifEmpty : s;
    }

    /** Shortened at a word where possible. */
    private static String cut(String s, int max) {
        if (s.length() <= max) return s;
        String head = s.substring(0, max);
        int space = s.charAt(max) == ' ' ? max : head.lastIndexOf(' ');
        return (space > max / 2 ? head.substring(0, space) : head).replaceAll("[ ,;:/&(-]+$", "");
    }
}
