package com.gymvip.performance;

import com.gymvip.entity.Account;
import com.gymvip.security.JwtService;
import com.gymvip.security.TotpService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * EMP-17: Benchmark controlado de latencia (p50/p95/p99), rendimiento (ops/s)
 * La concurrencia de reservas reales se verifica en ClassReservationConcurrencyIntegrationTest.
 */
class EnterprisePerformanceAndConcurrencyBenchmarkTest {

    @Test
    void jwtAndTotpThroughputMeetsSlaUnderSequentialLoad() {
        JwtService jwtService = new JwtService();
        TotpService totpService = new TotpService();
        String secret = totpService.generateSecret();
        long currentStep = Instant.now().getEpochSecond() / 30L;
        List<Long> latenciesNs = new ArrayList<>(500);

        Account sample = new Account();
        sample.setId(UUID.randomUUID());
        sample.setEmail("warmup@vipcenterfit.pe");
        sample.setRoles(Set.of("ADMIN"));

        // Warmup JVM
        for (int i = 0; i < 50; i++) {
            String tok = jwtService.generateToken(sample, UUID.randomUUID().toString(), LocalDateTime.now().plusHours(4));
            assertTrue(jwtService.validateAndExtractClaims(tok).isPresent());
        }

        long startWallNs = System.nanoTime();
        for (int i = 0; i < 500; i++) {
            long t0 = System.nanoTime();
            Account acc = new Account();
            acc.setId(UUID.randomUUID());
            acc.setEmail("user" + i + "@vipcenterfit.pe");
            acc.setRoles(Set.of("CLIENTE"));

            String token = jwtService.generateToken(acc, UUID.randomUUID().toString(), LocalDateTime.now().plusHours(24));
            var parsed = jwtService.validateAndExtractClaims(token);
            String chal = jwtService.generateMfaChallengeToken(acc);
            var chalParsed = jwtService.validateMfaChallengeToken(chal);
            String code = totpService.generateCodeForStep(secret, currentStep);
            assertTrue(parsed.isPresent());
            assertTrue(chalParsed.isPresent());
            assertTrue(totpService.verifyCode(secret, code));
            latenciesNs.add(System.nanoTime() - t0);
        }
        long elapsedMs = Math.max(1L, (System.nanoTime() - startWallNs) / 1_000_000L);

        Collections.sort(latenciesNs);
        double p50Ms = latenciesNs.get((int) (latenciesNs.size() * 0.50)) / 1_000_000.0;
        double p95Ms = latenciesNs.get((int) (latenciesNs.size() * 0.95)) / 1_000_000.0;
        double p99Ms = latenciesNs.get((int) (latenciesNs.size() * 0.99)) / 1_000_000.0;
        double opsPerSec = 500.0 * 1000.0 / elapsedMs;

        System.out.printf(
                "[PERF BENCHMARK] 500x(JWT+MFA_Challenge+TOTP): elapsed=%dms, throughput=%.1f ops/s, p50=%.3fms, p95=%.3fms, p99=%.3fms%n",
                elapsedMs, opsPerSec, p50Ms, p95Ms, p99Ms
        );
        assertTrue(p95Ms < 50.0, "p95 esperado < 50ms en benchmark local");
    }

}
