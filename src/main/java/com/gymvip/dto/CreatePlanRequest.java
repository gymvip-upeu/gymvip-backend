package com.gymvip.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

public record CreatePlanRequest(
        @NotBlank(message = "El nombre del plan no puede estar vacío")
        String name,

        String description,

        @NotNull(message = "La duración es obligatoria")
        @Min(value = 1, message = "La duración debe ser de al menos 1 día")
        Integer durationDays,

        @NotNull(message = "El precio es obligatorio")
        @Positive(message = "El precio en PEN debe ser mayor a 0")
        BigDecimal pricePen,

        String benefits, String conditions, @jakarta.validation.Valid PlanAccessTermsRequest accessTerms
) {
 public CreatePlanRequest(String name, String description, Integer durationDays, BigDecimal pricePen, String benefits) {
 this(name, description, durationDays, pricePen, benefits, null, null);
 }
 public CreatePlanRequest(String name, String description, Integer durationDays, BigDecimal pricePen, String benefits, String conditions) {
 this(name, description, durationDays, pricePen, benefits, conditions, null);
 }
}
