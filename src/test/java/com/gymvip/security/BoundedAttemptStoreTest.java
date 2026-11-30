package com.gymvip.security;

import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.ArrayList;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class BoundedAttemptStoreTest {
    @Test
    void loginBlockLastsFullTtlFromThresholdWithoutExtendingOnBlockedFailures() {
        var clock = new MutableClock();
        var store = new BoundedAttemptStore(clock, 8, Duration.ofMinutes(5));
        store.failure("account", 5);
        clock.advance(Duration.ofSeconds(299));
        for (int i = 0; i < 4; i++) store.failure("account", 5);
        assertTrue(store.isBlocked("account", -1));
        assertEquals(300, store.retryAfterSeconds("account"));
        clock.advance(Duration.ofSeconds(299));
        store.failure("account", 5);
        assertEquals(1, store.retryAfterSeconds("account"));
        clock.advance(Duration.ofSeconds(1));
        assertFalse(store.isBlocked("account", -1));
    }

    @Test
    void requestBudgetWindowDoesNotSlideWhenConsumed() {
        var clock = new MutableClock();
        var store = new BoundedAttemptStore(clock, 8, Duration.ofMinutes(5));
        assertTrue(store.tryAcquire("request", 3));
        clock.advance(Duration.ofSeconds(299));
        assertTrue(store.tryAcquire("request", 3));
        assertTrue(store.tryAcquire("request", 3));
        assertFalse(store.tryAcquire("request", 3));
        clock.advance(Duration.ofSeconds(1));
        assertTrue(store.tryAcquire("request", 3));
    }

    @Test
    void requestBudgetRejectsMissingIdentityAndConsumesAtomically() {
        var store = new BoundedAttemptStore(Clock.systemUTC(), 8, Duration.ofMinutes(5));
        assertFalse(store.tryAcquire(null, 1));
        assertFalse(store.tryAcquire(" ", 1));
        assertTrue(store.tryAcquire("request", 1));
        assertFalse(store.tryAcquire("request", 1));
    }

    @Test
    void manyIdentitiesCannotEvictAnActiveBlockOrGrowPastCapacity() {
        MutableClock clock = new MutableClock();
        BoundedAttemptStore store = new BoundedAttemptStore(clock, 8, Duration.ofMinutes(5));
        for (int i = 0; i < 5; i++) store.failure("protected", 5);
        for (int i = 0; i < 10_000; i++) store.failure("identity-" + i, 5);
        assertTrue(store.isBlocked("protected", -1));
        assertTrue(store.isBlocked("new-identity", -1));
        assertEquals(5, store.attempts("protected"));
        clock.advance(Duration.ofMinutes(5));
        assertFalse(store.isBlocked("new-identity", -1));
        store.failure("new-identity", 5);
        assertEquals(1, store.attempts("new-identity"));
        assertEquals(0, store.attempts("protected"));
    }

    @Test
    void idleIdentitiesExpireGloballyAndBlockedRequestsDoNotExtendTtl() {
        MutableClock clock = new MutableClock();
        BoundedAttemptStore store = new BoundedAttemptStore(clock, 2, Duration.ofMinutes(5));
        store.failure("old", 1);
        clock.advance(Duration.ofSeconds(299));
        store.failure("old", 1);
        assertEquals(1, store.retryAfterSeconds("old"));
        clock.advance(Duration.ofSeconds(1));
        store.failure("fresh-a", 1);
        store.failure("fresh-b", 1);
        assertEquals(0, store.attempts("old"));
        assertTrue(store.isBlocked("fresh-b", -1));
    }

    @Test
    void simultaneousFailuresAreNotLostAndConcurrentKeysRespectCapacity() throws Exception {
        BoundedAttemptStore store = new BoundedAttemptStore(Clock.systemUTC(), 32, Duration.ofMinutes(5));
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            var tasks = new ArrayList<Callable<Void>>();
            for (int i = 0; i < 200; i++) tasks.add(() -> { store.failure("same", 1000); return null; });
            for (Future<Void> result : executor.invokeAll(tasks)) result.get();
            assertEquals(200, store.attempts("same"));
            tasks.clear();
            for (int i = 0; i < 200; i++) {
                String key = "different-" + i;
                tasks.add(() -> { store.failure(key, 1); return null; });
            }
            for (Future<Void> result : executor.invokeAll(tasks)) result.get();
            assertTrue(store.isBlocked("never-recorded", -1));
            assertEquals(200, store.attempts("same"));
        } finally { executor.shutdownNow(); }
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-01-01T00:00:00Z");
        void advance(Duration duration) { instant = instant.plus(duration); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return instant; }
    }
}
