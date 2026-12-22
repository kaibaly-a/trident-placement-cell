package com.trident.placement.service.student;

import com.trident.placement.exception.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProfileRulesTest {

    @Test
    void urlsAreValidatedAndRestrictedToTheirSite() {
        assertEquals("https://www.linkedin.com/in/someone",
                ProfileRules.url(" https://www.linkedin.com/in/someone ", "LinkedIn", "linkedin.com"));
        assertEquals("https://linkedin.com/in/someone", ProfileRules.url("linkedin.com/in/someone", "LinkedIn", "linkedin.com"));
        assertEquals("https://github.com/someone", ProfileRules.url("https://github.com/someone", "GitHub", "github.com"));
        assertNull(ProfileRules.url("   ", "Portfolio", null));

        assertThrows(ApiException.class, () -> ProfileRules.url("https://linkedin.com.evil.io/in/x", "LinkedIn", "linkedin.com"));
        assertThrows(ApiException.class, () -> ProfileRules.url("https://notlinkedin.com/x", "LinkedIn", "linkedin.com"));
        assertThrows(ApiException.class, () -> ProfileRules.url("javascript:alert(1)", "Portfolio", null));
        assertThrows(ApiException.class, () -> ProfileRules.url("ftp://example.com", "Portfolio", null));
        assertThrows(ApiException.class, () -> ProfileRules.url("https://user:pass@example.com", "Portfolio", null));
        assertThrows(ApiException.class, () -> ProfileRules.url("https://localhost", "Portfolio", null));
        assertThrows(ApiException.class, () -> ProfileRules.url("https://exa mple.com", "Portfolio", null));
    }

    @Test
    void textIsTrimmedAndLimited() {
        assertEquals("Bhubaneswar, Odisha", ProfileRules.text("  Bhubaneswar,   Odisha ", "Location"));
        assertNull(ProfileRules.text("  ", "Location"));
        assertThrows(ApiException.class, () -> ProfileRules.text("x".repeat(121), "Location"));
        assertThrows(ApiException.class, () -> ProfileRules.text("<script>", "Location"));
    }

    @Test
    void skillsAreValidatedAndCaseInsensitive() {
        assertEquals("Spring Boot", ProfileRules.skillName("  Spring   Boot "));
        assertEquals("C++", ProfileRules.skillName("C++"));
        assertEquals("C#", ProfileRules.skillName("C#"));
        assertEquals(ProfileRules.skillKey("JAVA"), ProfileRules.skillKey("java"));
        assertThrows(ApiException.class, () -> ProfileRules.skillName("   "));
        assertThrows(ApiException.class, () -> ProfileRules.skillName(null));
        assertThrows(ApiException.class, () -> ProfileRules.skillName("x".repeat(41)));
        assertThrows(ApiException.class, () -> ProfileRules.skillName("<b>bold</b>"));
        assertEquals("TECHNICAL", ProfileRules.category("technical"));
        assertThrows(ApiException.class, () -> ProfileRules.category("OTHER"));
    }
}
