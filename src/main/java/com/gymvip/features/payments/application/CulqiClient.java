package com.gymvip.features.payments.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public interface CulqiClient {
    boolean configured();
    default String mode() { return configured() ? "CONFIGURED_REAL" : "UNCONFIGURED"; }
    JsonNode createLink(UUID operationId, BigDecimal amountPen, Instant expiresAt, String concept);
    JsonNode event(String eventId);
    JsonNode charge(String chargeId);
}
