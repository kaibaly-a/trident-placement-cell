package com.trident.placement.service.sms;

import org.springframework.stereotype.Component;

import java.util.List;

/** For development: everything works as with a real provider, but nothing is sent. */
@Component
class MockSmsProvider implements SmsProvider {

    @Override
    public String name() {
        return "mock";
    }

    @Override
    public List<String> problems(List<SmsTemplate> templates) {
        return List.of();
    }

    @Override
    public Result send(Message message) {
        return new Result(State.MOCKED, null, null, null);
    }
}
