package com.trident.placement.service.sms;

import com.trident.placement.entity.Drive;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The exact words students get. The fixed parts must match the approved DLT templates. */
class SmsTextTest {

    private static Drive drive(String company, String role) {
        Drive d = new Drive();
        d.setCompanyName(company);
        d.setRole(role);
        d.setLastDate(LocalDate.of(2027, 1, 5));
        return d;
    }

    private static String text(SmsEvent e, Drive d, String round) {
        return e.usual.fill(SmsText.variables(e, d, round));
    }

    @Test
    void approvedTemplatesAreFilledWithoutChangingTheirWording() {
        Drive d = drive("TCS", "Software Engineer");
        assertEquals("Dear Student, You can apply to TCS for Software Engineer by 05 Jan 2027, please see placement notice. T&P TRIDENT",
                text(SmsEvent.NEW_DRIVE, d, null));
        assertEquals("Dear Student, Drive details of TCS for Software Engineer have changed, please see placement notice. T&P TRIDENT",
                text(SmsEvent.DRIVE_UPDATED, d, null));
        assertEquals("Dear Student, Your result for Technical Round 1 of TCS drive is available . Please see placement notice. T&P, TRIDENT",
                text(SmsEvent.ROUND_RESULT, d, "TECHNICAL_ROUND_1"));
        assertEquals("Dear Student, Your result for Final Selection of TCS drive is available . Please see placement notice. T&P, TRIDENT",
                text(SmsEvent.ROUND_RESULT, d, "FINAL_RESULT"));
        assertEquals("Dear Student, There is an update on your offer from TCS in the placement portal . Please see placement notice. T&P, TRIDENT",
                text(SmsEvent.OFFER_UPDATE, d, null));
        assertEquals("Dear Student, a b c d, please check your mail. T&P TRIDENT", SmsTemplate.TP3.fill(List.of("a", "b", "c", "d")));
    }

    @Test
    void anyDriveFitsTheVariablesAndOneSms() {
        for (Drive d : List.of(drive("A".repeat(200), "B".repeat(150)), drive("Word ".repeat(40), "Longer role ".repeat(12)),
                drive("\u0915\u0902\u092A\u0928\u0940", " "), drive("Caf\u00E9 \u2013 R&D\u2122 [India]\n~", "Dev\u2019s `C#` | ${var4}"))) {
            for (SmsEvent e : SmsEvent.values()) {
                for (String round : List.of("HR", "X_".repeat(100), "_")) {
                    SmsText.variables(e, d, round).forEach(v -> assertTrue(!v.isBlank() && v.length() <= 30, v));
                    for (SmsTemplate t : SmsTemplate.values()) {
                        String s = t.fill(SmsText.variables(e, d, round));
                        assertTrue(s.length() <= 160 && s.matches("[ -Z_a-z]+"), s.length() + ": " + s);
                        assertFalse(s.contains("  "), s);
                    }
                }
            }
        }
        assertEquals("Cafe - R&DTM (India)", SmsText.variables(SmsEvent.NEW_DRIVE, drive("Caf\u00E9 \u2013 R&D\u2122 [India]\n~", "x"), null).get(1));
    }

    @Test
    void phoneNumbersOfTheErp() {
        for (String ok : List.of("9876543210", " 98765 43210 ", "09876543210", "919876543210", "+91-9876543210", "9876543210,9123456789", "123, 9876543210")) {
            assertEquals("919876543210", SmsSender.phone(ok), ok);
        }
        for (String bad : List.of("", "987654321", "98765432109", "1234567890", "98765432109123456789", "none")) assertNull(SmsSender.phone(bad), bad);
        assertNull(SmsSender.phone(null));
    }
}
