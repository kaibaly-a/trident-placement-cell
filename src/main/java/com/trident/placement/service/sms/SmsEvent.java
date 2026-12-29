package com.trident.placement.service.sms;

import java.util.Locale;

/** What a student can be texted about, with the approved template used unless the settings name another. */
public enum SmsEvent {
    NEW_DRIVE(SmsTemplate.TP2),
    DRIVE_UPDATED(SmsTemplate.TP2),
    ROUND_RESULT(SmsTemplate.TP5),
    OFFER_UPDATE(SmsTemplate.TP5);

    final SmsTemplate usual;

    SmsEvent(SmsTemplate usual) {
        this.usual = usual;
    }

    /** NEW_DRIVE is "new-drive" in the settings. */
    String key() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
