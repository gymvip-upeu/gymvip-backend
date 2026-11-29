package com.gymvip.service;

import com.gymvip.features.plans.application.PlanOwnershipPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class PlanOwnershipPolicyTest {
    @Test void permitsOnlyExplicitOwner() {
        UUID company = UUID.randomUUID();
        assertDoesNotThrow(() -> PlanOwnershipPolicy.requireOwner(company, company));
        assertThrows(AccessDeniedException.class, () -> PlanOwnershipPolicy.requireOwner(company, UUID.randomUUID()));
        assertThrows(AccessDeniedException.class, () -> PlanOwnershipPolicy.requireOwner(company, null));
    }
}
