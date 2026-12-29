package com.trident.placement.service.sms;

import java.util.List;

/** An SMS company. To change it, add another implementation and name it in app.sms.provider. */
interface SmsProvider {

    record Message(String phone, String text, SmsTemplate template) {
    }

    /**
     * ACCEPTED: the provider took the message; this does not mean it was delivered.
     * REJECTED: the provider refused it. BAD_NUMBER: refused because of this student's number.
     * UNKNOWN: no clear answer, so it may have been sent. Never sent again automatically.
     * MOCKED: nothing was sent.
     */
    enum State {ACCEPTED, REJECTED, BAD_NUMBER, UNKNOWN, MOCKED}

    record Result(State state, String transactionId, Integer parts, String response) {
    }

    String name();

    /** Settings that are missing or wrong for these templates. Names only, never values. */
    List<String> problems(List<SmsTemplate> templates);

    Result send(Message message);
}
