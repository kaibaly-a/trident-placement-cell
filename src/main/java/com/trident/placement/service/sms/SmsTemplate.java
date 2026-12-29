package com.trident.placement.service.sms;

import java.util.List;
import java.util.Locale;

/**
 * The templates approved for the college on DLT. Operators block a text that differs from the approved
 * one, so the wording must never be edited here. The DLT Content IDs are in the settings (app.sms.content-id).
 */
public enum SmsTemplate {
    /** T & P 2 */
    TP2("1450158", "Dear Student, ${var1} ${var2} ${var3} ${var4} please see placement notice. T&P TRIDENT", ","),
    /** T & P 3. The portal sends no email, so no event uses this one unless the settings say so. */
    TP3("1450162", "Dear Student, ${var1} ${var2} ${var3} ${var4} please check your mail. T&P TRIDENT", ","),
    /** T & P 5 */
    TP5("1450159", "Dear Student, ${var1} ${var2} ${var3} ${var4} . Please see placement notice. T&P, TRIDENT", "");

    public static final int VARIABLES = 4;
    /** DLT allows 30 characters in place of one variable. */
    public static final int MAX_VARIABLE = 30;

    /** Twispire's own id: for reference in their panel, not sent. */
    final String twispireId;
    private final String wording;
    /** Ends the last variable, where the approved text continues the sentence. */
    private final String ending;

    SmsTemplate(String twispireId, String wording, String ending) {
        this.twispireId = twispireId;
        this.wording = wording;
        this.ending = ending;
    }

    String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    String fill(List<String> variables) {
        if (variables.size() != VARIABLES) throw new IllegalArgumentException(name() + " needs " + VARIABLES + " variables");
        String text = wording;
        for (int i = 0; i < VARIABLES; i++) {
            String value = i == VARIABLES - 1 ? variables.get(i) + ending : variables.get(i);
            if (value.isBlank() || value.length() > MAX_VARIABLE) {
                throw new IllegalArgumentException("Variable " + (i + 1) + " of " + name() + " is empty or too long");
            }
            text = text.replace("${var" + (i + 1) + "}", value);
        }
        return text;
    }
}
