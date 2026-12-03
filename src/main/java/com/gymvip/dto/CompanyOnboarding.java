package com.gymvip.dto;

import jakarta.validation.constraints.*;
import java.util.UUID;

public final class CompanyOnboarding {
    private CompanyOnboarding() {}

    public record Approval(@NotNull UUID requestId, boolean contactAuthorized) {}

    public record Direct(@NotNull UUID requestId, @NotBlank String ruc,
            @Size(max = 150) String commercialName,
            @NotBlank @Size(max = 100) String city, @NotBlank @Size(max = 100) String district,
            @NotBlank @Size(max = 150) String contactName, @NotBlank @Email @Size(max = 160) String contactEmail,
            @NotBlank @Size(max = 40) String contactPhone, @Min(1) @Max(100) Integer branchesCount,
            @PositiveOrZero @Max(1000000) Integer estimatedMembers, @Size(max = 40) String requestedPlanCode,
            Boolean startTrial, boolean contactAuthorized) {
        @Override public String toString() { return "Direct[company onboarding]"; }
    }
}
