package com.gymvip.service;

import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.integration.ApiPeruDevRucClient.Lookup;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Service
public class CompanyRucLookupService {
    private static final Duration FRESH = Duration.ofHours(24);
    private static final Duration IP_WINDOW = Duration.ofMinutes(5);
    private static final Duration GLOBAL_WINDOW = Duration.ofHours(1);
    private final ApiPeruDevRucClient provider;
    private final Clock clock;
    private final int perIp;
    private final int globalLimit;
    private final Map<String, ArrayDeque<Instant>> ips = new HashMap<>();
    private final ArrayDeque<Instant> global = new ArrayDeque<>();
    private final LinkedHashMap<String, Lookup> cache = new LinkedHashMap<>(32, .75f, true);
    private final Map<String, CompletableFuture<Lookup>> pending = new HashMap<>();

    public CompanyRucLookupService(ApiPeruDevRucClient provider, Clock clock,
            @Value("${app.company-ruc.per-ip-limit:10}") int perIp,
            @Value("${app.company-ruc.global-limit:100}") int globalLimit) {
        this.provider = provider;
        this.clock = clock;
        this.perIp = Math.max(1, perIp);
        this.globalLimit = Math.max(1, globalLimit);
    }

    public Lookup publicLookup(String ruc, String remoteAddress) {
        if (!admit(remoteAddress)) {
            return failure("RATE_LIMITED", true, "Se alcanzó el límite de consultas. Intenta más tarde.", null);
        }
        return lookup(ruc);
    }

    private static void expire(ArrayDeque<Instant> times, Instant cutoff) {
        while (!times.isEmpty() && !times.getFirst().isAfter(cutoff)) times.removeFirst();
    }

    private synchronized boolean admit(String ip) {
        Instant now = clock.instant();
        expire(global, now.minus(GLOBAL_WINDOW));
        if (global.size() >= globalLimit) return false;
        ips.values().removeIf(times -> {
            expire(times, now.minus(IP_WINDOW));
            return times.isEmpty();
        });
        var times = ips.computeIfAbsent(ip, ignored -> new ArrayDeque<>());
        if (times.size() >= perIp) return false;
        times.addLast(now);
        global.addLast(now);
        return true;
    }

    public synchronized long retryAfter(String ip) {
        Instant now = clock.instant();
        Instant until = now;
        if (global.size() >= globalLimit) until = global.getFirst().plus(GLOBAL_WINDOW);
        var times = ips.get(ip);
        if (times != null && times.size() >= perIp && times.getFirst().plus(IP_WINDOW).isAfter(until)) {
            until = times.getFirst().plus(IP_WINDOW);
        }
        return Math.max(1, Duration.between(now, until).toSeconds() + 1);
    }

    public Lookup lookup(String ruc) {
        if (!ApiPeruDevRucClient.validRuc(ruc)) {
            return failure("INVALID_RUC", false, "Revisa los once dígitos y el dígito verificador del RUC.", null);
        }
        CompletableFuture<Lookup> future;
        boolean owner;
        synchronized (this) {
            Lookup previous = cache.get(ruc);
            Instant now = clock.instant();
            if (previous != null && !previous.checkedAt().isAfter(now) && previous.checkedAt().plus(FRESH).isAfter(now)) {
                return previous.asCached(now);
            }
            future = pending.get(ruc);
            owner = future == null;
            if (owner) {
                if (pending.size() >= 32) return failure("PROVIDER_UNAVAILABLE", true, "Reintenta la consulta más tarde.", ruc);
                future = new CompletableFuture<>();
                pending.put(ruc, future);
            }
        }
        if (!owner) return future.join();
        try {
            Lookup result = provider.lookup(ruc);
            if (result == null || !ruc.equals(result.ruc()) || result.checkedAt() == null) {
                result = failure("PROVIDER_INVALID_RESPONSE", false, "No se obtuvo un resultado fiscal válido.", ruc);
            } else if ("PROVIDER_NOT_CONFIGURED".equals(result.code()) || "PROVIDER_AUTH_ERROR".equals(result.code())) {
                result = failure(result.code(), false, "La consulta fiscal no está disponible en este momento.", ruc);
            }
            if (result.success()) {
                synchronized (this) {
                    cache.put(ruc, result);
                    if (cache.size() > 1024) cache.pollFirstEntry();
                }
            }
            future.complete(result);
            return result;
        } catch (RuntimeException | Error error) {
            future.completeExceptionally(error);
            throw error;
        } finally {
            synchronized (this) { pending.remove(ruc); }
        }
    }

    private Lookup failure(String code, boolean retryable, String message, String ruc) {
        return new Lookup(false, code, retryable, message, ruc, null, null, null, null, clock.instant());
    }
}
