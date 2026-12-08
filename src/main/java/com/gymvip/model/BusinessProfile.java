package com.gymvip.model;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

public record BusinessProfile(UUID organizationId, boolean configured, BusinessType primaryType,
                              List<BusinessType> disciplines, long revision) {
    public static BusinessProfile unconfigured(UUID organizationId) {
        return new BusinessProfile(organizationId, false, null, List.of(), 0);
    }

    public static List<BusinessType> validate(BusinessType primary, List<BusinessType> disciplines, long revision) {
        if (primary == null || disciplines == null || disciplines.isEmpty() || disciplines.size() > BusinessType.values().length
                || disciplines.stream().anyMatch(java.util.Objects::isNull) || revision < 0 || revision == Long.MAX_VALUE) {
            throw new IllegalArgumentException("Selecciona un tipo principal y entre una y seis actividades válidas.");
        }
        var unique = new LinkedHashSet<>(disciplines);
        if (unique.size() != disciplines.size() || !unique.contains(primary)) {
            throw new IllegalArgumentException("Incluye el tipo principal entre las actividades, sin duplicarlas.");
        }
        return List.copyOf(unique);
    }
}
