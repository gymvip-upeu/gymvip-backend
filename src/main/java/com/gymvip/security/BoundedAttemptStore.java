package com.gymvip.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * Instance-local bounded budget. Requests have fixed windows; failed logins retain the existing
 * inactivity window and freeze its start at the blocking failure. All transitions are atomic.
 * At capacity, unknown keys fail closed until an entry expires; active blocks are never evicted.
 * Keys are digests of fixed size and must never be exported as metric labels.
 * Multiple replicas require an additional shared/perimeter budget.
 */
public final class BoundedAttemptStore {
    private record Attempt(int count, int limit, long startedAt) {}
    private final Map<String, Attempt> entries = new HashMap<>();
    private final Clock clock;
    private final int capacity;
    private final long ttlMillis;
    private long nextSweep;
    private long nextExpiration = Long.MAX_VALUE;

    public BoundedAttemptStore(Clock clock, int capacity, Duration ttl) {
        if (capacity < 1 || capacity > 100_000 || ttl.isNegative() || ttl.isZero() || ttl.toMillis() < 1) {
            throw new IllegalArgumentException("Invalid attempt-store capacity or TTL");
        }
        this.clock = java.util.Objects.requireNonNull(clock);
        this.capacity = capacity;
        this.ttlMillis = ttl.toMillis();
    }

    public synchronized boolean isBlocked(String key, int limitOverride) {
        if (key == null || key.isBlank()) return false;
        long now = clock.millis();
        sweepIfNeeded(now);
        Attempt attempt = current(digest(key), now);
        return attempt == null ? entries.size() >= capacity
                : attempt.count >= (limitOverride > 0 ? limitOverride : attempt.limit);
    }

    public synchronized void failure(String key, int limit) {
        record(key, limit, true);
    }

    private void record(String key, int limit, boolean slideBeforeBlock) {
        if (key == null || key.isBlank()) return;
        long now = clock.millis();
        sweepIfNeeded(now);
        String digest = digest(key);
        Attempt previous = current(digest, now);
        int effectiveLimit = Math.max(1, limit);
        if (previous == null) {
            if (entries.size() < capacity) {
                entries.put(digest, new Attempt(1, effectiveLimit, now));
                nextExpiration = Math.min(nextExpiration, now + ttlMillis);
            }
        } else {
            long startedAt = slideBeforeBlock && previous.count < effectiveLimit ? now : previous.startedAt;
            entries.put(digest, new Attempt(Math.min(previous.count + 1, effectiveLimit), effectiveLimit, startedAt));
        }
    }

    /** Atomic check and consume for request budgets (login failures use failure instead). */
    public synchronized boolean tryAcquire(String key, int limit) {
        if (key == null || key.isBlank() || limit < 1) return false;
        if (isBlocked(key, limit)) return false;
        record(key, limit, false);
        return true;
    }

    public synchronized long retryAfterSeconds(String key) {
        long now = clock.millis();
        sweepIfNeeded(now);
        Attempt attempt = key == null ? null : current(digest(key), now);
        long expiresAt = attempt != null ? attempt.startedAt + ttlMillis : entries.size() >= capacity ? nextExpiration : now;
        return Math.max(0, (expiresAt - now + 999) / 1000);
    }

    public synchronized int attempts(String key) {
        long now = clock.millis();
        sweepIfNeeded(now);
        Attempt attempt = key == null ? null : current(digest(key), now);
        return attempt == null ? 0 : attempt.count;
    }

    public synchronized void success(String key) { if (key != null) entries.remove(digest(key)); }
    public synchronized void clear() { entries.clear(); nextExpiration = Long.MAX_VALUE; }

    /** Also invoked periodically by owning Spring services, to expire idle identities. */
    public synchronized void expire() {
        long now = clock.millis();
        entries.values().removeIf(a -> now - a.startedAt >= ttlMillis);
        nextExpiration = entries.values().stream().mapToLong(a -> a.startedAt + ttlMillis).min().orElse(Long.MAX_VALUE);
        nextSweep = now + Math.min(ttlMillis, 30_000);
    }

    private void sweepIfNeeded(long now) {
        if (now >= nextSweep || (entries.size() >= capacity && now >= nextExpiration)) expire();
    }

    private Attempt current(String key, long now) {
        Attempt value = entries.get(key);
        if (value != null && now - value.startedAt >= ttlMillis) { entries.remove(key); return null; }
        return value;
    }

    private static String digest(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 unavailable", ex); }
    }
}
