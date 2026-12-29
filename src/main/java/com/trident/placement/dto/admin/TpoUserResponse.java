package com.trident.placement.dto.admin;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A TPO account as shown on the admin "TPO Users" screen. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TpoUserResponse {
    private Long id;
    private String name;
    private String email;
    private String institution; // TAT / TACT / null
    private boolean active;
    private String createdAt;   // ISO date-time
    private String updatedAt;   // ISO date-time
}
