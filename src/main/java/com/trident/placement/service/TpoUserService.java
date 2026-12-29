package com.trident.placement.service;

import com.trident.placement.dto.admin.TpoUserCreateRequest;
import com.trident.placement.dto.admin.TpoUserResponse;
import com.trident.placement.entity.Admin;
import com.trident.placement.enums.Institution;
import com.trident.placement.enums.Role;
import com.trident.placement.repository.AdminRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Admin-side management of TPO accounts (rows in the admins table with role = TPO).
 *
 * Accounts are never hard-deleted: round_shortlist.updated_by_id references admins(id),
 * so removing a TPO who has made shortlisting decisions would violate that foreign key.
 * Deactivating an account blocks login instead (see AuthService / AzureJwtAuthFilter).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TpoUserService {

    private final AdminRepository adminRepository;

    @Transactional(readOnly = true)
    public List<TpoUserResponse> listTpoUsers() {
        return adminRepository.findByRoleOrderByNameAsc(Role.TPO).stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    @Transactional
    public TpoUserResponse createTpoUser(TpoUserCreateRequest request) {
        String email = request.getEmail().trim().toLowerCase(Locale.ROOT);
        String name = request.getName().trim();

        if (name.isEmpty()) {
            throw new IllegalArgumentException("Name is required");
        }
        if (adminRepository.existsByEmailIgnoreCase(email)) {
            throw new IllegalStateException("An account with this email already exists");
        }

        Admin saved = adminRepository.save(Admin.builder()
                .name(name)
                .email(email)
                .role(Role.TPO)
                .institution(institution(request.getInstitution()))
                .build());

        log.info("TPO account created: {}", email);
        return toResponse(saved);
    }

    /** Flips a TPO account between active and disabled. */
    @Transactional
    public TpoUserResponse toggleActive(Long id) {
        Admin admin = adminRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("TPO account not found: " + id));

        if (admin.getRole() != Role.TPO) {
            throw new IllegalArgumentException("Only TPO accounts can be changed here");
        }

        admin.setActive(!admin.isActive());
        Admin saved = adminRepository.save(admin);
        log.info("TPO account {} is now {}", saved.getEmail(), saved.isActive() ? "ACTIVE" : "DISABLED");
        return toResponse(saved);
    }

    /** Sets the institution preselected on the TPO's drive form. Blank clears it. */
    @Transactional
    public TpoUserResponse setInstitution(Long id, String institution) {
        Admin admin = adminRepository.findById(id)
                .filter(a -> a.getRole() == Role.TPO)
                .orElseThrow(() -> new IllegalArgumentException("TPO account not found: " + id));
        admin.setInstitution(institution(institution));
        return toResponse(adminRepository.save(admin));
    }

    private static Institution institution(String value) {
        if (value == null || value.isBlank()) return null;
        return Institution.parse(value).orElseThrow(() -> new IllegalArgumentException("Unknown institution: " + value));
    }

    private TpoUserResponse toResponse(Admin a) {
        return TpoUserResponse.builder()
                .id(a.getId())
                .name(a.getName())
                .email(a.getEmail())
                .institution(a.getInstitution() == null ? null : a.getInstitution().name())
                .active(a.isActive())
                .createdAt(a.getCreatedAt() == null ? null : a.getCreatedAt().toString())
                .updatedAt(a.getUpdatedAt() == null ? null : a.getUpdatedAt().toString())
                .build();
    }
}
