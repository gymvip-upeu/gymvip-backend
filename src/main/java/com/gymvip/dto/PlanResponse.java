package com.gymvip.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record PlanResponse(
        UUID id,
        String name,
        String description,
        int durationDays,
        BigDecimal pricePen,
        String benefits,
        String status,
        int version,
        LocalDateTime createdAt,
        LocalDateTime updatedAt, String conditions, com.gymvip.model.PlanAccessTerms accessTerms
) {
    public PlanResponse(UUID id, String name, String description, int durationDays, BigDecimal pricePen, String benefits,
                        String status, int version, LocalDateTime createdAt, LocalDateTime updatedAt, String conditions) {
        this(id, name, description, durationDays, pricePen, benefits, status, version, createdAt, updatedAt, conditions,
                com.gymvip.model.PlanAccessTerms.individual());
    }
}
