package com.gymvip.dto;

import com.gymvip.model.PlanAccessTerms;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;

public record PlanAccessTermsRequest(@NotNull PlanAccessTerms.Mode mode,
                                    @NotNull @Min(1) @Max(200) @Digits(integer=3,fraction=0) BigDecimal maxMembers,
                                    @Min(1) @Max(10000) @Digits(integer=5,fraction=0) BigDecimal includedSessions) {
    public PlanAccessTerms toTerms() {
        return new PlanAccessTerms(mode, maxMembers.intValueExact(), includedSessions == null ? null : includedSessions.intValueExact());
    }
}
