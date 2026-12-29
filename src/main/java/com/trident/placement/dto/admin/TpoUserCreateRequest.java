package com.trident.placement.dto.admin;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Request body for POST /api/admin/tpo-users
 *
 * The email must be the TPO's Microsoft (Azure AD) sign-in address, because that is
 * what AuthService / AzureJwtAuthFilter match against the admins table at login.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TpoUserCreateRequest {

    @NotBlank(message = "Name is required")
    @Size(max = 255, message = "Name must be at most 255 characters")
    private String name;

    @NotBlank(message = "Email is required")
    @Email(message = "Enter a valid email address")
    @Size(max = 255, message = "Email must be at most 255 characters")
    private String email;

    /** TAT, TACT or null. Default institution on the drive form. */
    @Size(max = 10)
    private String institution;
}
