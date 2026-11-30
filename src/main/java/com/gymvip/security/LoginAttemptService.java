package com.gymvip.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** Bounded service/MFA account budget, independent from controller admission budgets. */
@Service
public class LoginAttemptService {
    public static final int MAX_ATTEMPTS = LoginRateLimitPolicy.DEFAULT_MAX_ATTEMPTS;
    public static final long LOCK_TIME_SECONDS = LoginRateLimitPolicy.LOCK_TIME_SECONDS;

    public static class AttemptRecord {
        private final int attempts;
        private final int maxAttempts;
        private final Instant lastAttempt;
        public AttemptRecord(int attempts, Instant lastAttempt) { this(attempts, MAX_ATTEMPTS, lastAttempt); }
        public AttemptRecord(int attempts, int maxAttempts, Instant lastAttempt) {
            this.attempts = attempts; this.maxAttempts = maxAttempts; this.lastAttempt = lastAttempt;
        }
        public int getAttempts() { return attempts; }
        public int getMaxAttempts() { return maxAttempts; }
        public Instant getLastAttempt() { return lastAttempt; }
    }

    private final BoundedAttemptStore attempts;
    public LoginAttemptService() { this(Clock.systemUTC(), 10_000); }
    @Autowired
    public LoginAttemptService(@Value("${auth.rate-limit.max-entries:${AUTH_RATE_LIMIT_MAX_ENTRIES:10000}}") int capacity) { this(Clock.systemUTC(), capacity); }
    public LoginAttemptService(Clock clock, int capacity) { attempts = new BoundedAttemptStore(clock, capacity, Duration.ofSeconds(LOCK_TIME_SECONDS)); }
    public void loginFailed(String key) { loginFailed(key, MAX_ATTEMPTS); }
    public void loginFailed(String key, int limit) { attempts.failure(LoginRateLimitPolicy.normalizeKey(key), limit > 0 ? limit : MAX_ATTEMPTS); }
    public void loginSucceeded(String key) { reset(key); }
    public boolean isBlocked(String key) { return isBlocked(key, -1); }
    public boolean isBlocked(String key, int limit) { return attempts.isBlocked(LoginRateLimitPolicy.normalizeKey(key), limit); }
    public long getRetryAfterSeconds(String key) { return attempts.retryAfterSeconds(LoginRateLimitPolicy.normalizeKey(key)); }
    public int getAttempts(String key) { return attempts.attempts(LoginRateLimitPolicy.normalizeKey(key)); }
    public void reset(String key) { attempts.success(LoginRateLimitPolicy.normalizeKey(key)); }
    public void clearAll() { attempts.clear(); }
    @Scheduled(fixedDelay = 30_000)
    public void expireIdleAttempts() { attempts.expire(); }
}
