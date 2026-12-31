package com.trident.placement.service.placement;

import com.trident.placement.exception.ApiException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * The signed-in TPO or administrator, from the validated Azure AD token.
 *
 * Global security is currently permitAll and @PreAuthorize is not enabled, so this check is what
 * protects the placement endpoints and their documents.
 */
@Component
public class CurrentStaff {

    /** For responses that only leave something out when the caller is not signed in as staff. */
    public boolean isStaff() {
        try {
            require();
            return true;
        } catch (ApiException e) {
            return false;
        }
    }

    /** @return the caller's email, for the audit trail */
    public String require() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken
                || auth.getName() == null || auth.getName().isBlank()) {
            throw ApiException.unauthorized();
        }
        boolean staff = auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_TPO".equals(a.getAuthority()) || "ROLE_ADMIN".equals(a.getAuthority()));
        if (!staff) throw ApiException.forbidden("Placement records are only available to the placement office.");
        return auth.getName();
    }

    /** As {@link #require()}, but administrators only. */
    public String requireAdmin() {
        String email = require();
        if (SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .noneMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) {
            throw ApiException.forbidden("Only an administrator can do this.");
        }
        return email;
    }
}
