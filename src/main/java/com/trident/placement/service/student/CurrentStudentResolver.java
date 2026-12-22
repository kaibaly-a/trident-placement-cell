package com.trident.placement.service.student;

import com.trident.placement.entity.Student;
import com.trident.placement.exception.ApiException;
import com.trident.placement.repository.StudentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * The signed-in student, derived ONLY from the validated Azure AD token (set by AzureJwtAuthFilter).
 * No endpoint accepts a registration number from the client for ownership decisions.
 *
 * Global security is currently permitAll, so this check is what protects the student endpoints.
 */
@Component
@RequiredArgsConstructor
public class CurrentStudentResolver {

    private final StudentRepository studentRepository;

    public Student require() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken
                || auth.getName() == null || auth.getName().isBlank()) {
            throw ApiException.unauthorized();
        }
        boolean student = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).anyMatch("ROLE_STUDENT"::equals);
        if (!student) throw ApiException.forbidden("This page is only available to students.");

        String email = auth.getName();
        return studentRepository.findByMsUserPrincipalName(email)
                .or(() -> studentRepository.findByEmail(email))
                .orElseThrow(() -> ApiException.forbidden("No student record is linked to this account."));
    }

    /** Email / UPN of the caller, for audit logs. */
    public String actor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
