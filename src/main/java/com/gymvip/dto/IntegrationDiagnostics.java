package com.gymvip.dto;

import com.gymvip.enums.IntegrationState;
import java.time.Instant;
import java.util.List;

/** No credentials, recipient data, request bodies, DSNs or provider payloads. */
public final class IntegrationDiagnostics {
    private IntegrationDiagnostics() {}
    public record RuntimeEnvironment(String platform,String revision) {}
    public record Provider(String id,String label,IntegrationState state,String environment,
            Boolean configured,String availability,String authentication,Instant checkedAt,
            Instant lastSuccessfulAt,Long latencyMs,String errorCode,String errorMessage,
            String correlationId,String recommendedAction,List<String> evidence,
            String deployedRevision,boolean activeCheckSupported) {}
    public record History(String providerId,IntegrationState state,Instant checkedAt,
                          String errorCode,String correlationId) {}
    public record Snapshot(RuntimeEnvironment environment,List<Provider> providers,
            Instant checkedAt,String correlationId,Instant cacheExpiresAt,List<History> history) {}
}
