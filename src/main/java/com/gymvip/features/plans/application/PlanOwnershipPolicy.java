package com.gymvip.features.plans.application;

import org.springframework.security.access.AccessDeniedException;
import java.util.UUID;

public final class PlanOwnershipPolicy {
    private PlanOwnershipPolicy() {}
    public static void requireOwner(UUID organizationId, UUID planOrganizationId) {
        if (organizationId == null || !organizationId.equals(planOrganizationId)) {
            throw new AccessDeniedException("El plan no pertenece a la empresa seleccionada.");
        }
    }
}
