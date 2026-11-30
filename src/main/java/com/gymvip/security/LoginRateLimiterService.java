package com.gymvip.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;

/** Bounded per-instance login account/IP budgets; replicas also require perimeter throttling. */
@Service
public class LoginRateLimiterService {
    public static final int MAX_ATTEMPTS = LoginRateLimitPolicy.DEFAULT_MAX_ATTEMPTS;
    public static final long LOCK_TIME_DURATION_MS = LoginRateLimitPolicy.LOCK_TIME_MILLIS;
    private final BoundedAttemptStore attempts;
    private final BoundedAttemptStore ipAttempts;
    private final int ipMaxAttempts;

    public LoginRateLimiterService() { this(Clock.systemUTC(), 10_000, 120); }

    @Autowired
    public LoginRateLimiterService(@Value("${auth.rate-limit.max-entries:${AUTH_RATE_LIMIT_MAX_ENTRIES:10000}}") int capacity,
                                  @Value("${auth.rate-limit.ip-max-attempts:${AUTH_RATE_LIMIT_IP_MAX_ATTEMPTS:120}}") int ipMaxAttempts) {
        this(Clock.systemUTC(), capacity, ipMaxAttempts);
    }

    public LoginRateLimiterService(Clock clock, int capacity, int ipMaxAttempts) {
        if (ipMaxAttempts < 10 || ipMaxAttempts > 100_000) throw new IllegalArgumentException("Invalid IP attempt limit");
        this.attempts = new BoundedAttemptStore(clock, capacity, Duration.ofMillis(LOCK_TIME_DURATION_MS));
        this.ipAttempts = new BoundedAttemptStore(clock, capacity, Duration.ofMillis(LOCK_TIME_DURATION_MS));
        this.ipMaxAttempts = ipMaxAttempts;
    }

    public String resolveAttemptKey(String ip, String identifier) { return LoginRateLimitPolicy.resolveAttemptKey(ip, identifier); }
    public boolean isBlocked(String key) { return isBlocked(key, -1); }
    public boolean isBlocked(String key, int maxAttempts) { return attempts.isBlocked(LoginRateLimitPolicy.normalizeKey(key), maxAttempts); }
    public void recordFailedAttempt(String key) { recordFailedAttempt(key, MAX_ATTEMPTS); }
    public void recordFailedAttempt(String key, int maxAttempts) { attempts.failure(LoginRateLimitPolicy.normalizeKey(key), maxAttempts > 0 ? maxAttempts : MAX_ATTEMPTS); }
    public long getRetryAfterSeconds(String key) { return attempts.retryAfterSeconds(LoginRateLimitPolicy.normalizeKey(key)); }
    public int getAttempts(String key) { return attempts.attempts(LoginRateLimitPolicy.normalizeKey(key)); }
    public void recordSuccessfulAttempt(String key) { attempts.success(LoginRateLimitPolicy.normalizeKey(key)); }

    public boolean isIpBlocked(String ip) { return ipAttempts.isBlocked(ipKey(ip), ipMaxAttempts); }
    public void recordIpFailure(String ip) { ipAttempts.failure(ipKey(ip), ipMaxAttempts); }
    public long getIpRetryAfterSeconds(String ip) { return ipAttempts.retryAfterSeconds(ipKey(ip)); }
    private String ipKey(String ip) { return ip == null || ip.isBlank() ? "unknown" : ip.trim(); }

    @Scheduled(fixedDelay = 30_000)
    public void expireIdleAttempts() { attempts.expire(); ipAttempts.expire(); }
    public void resetAll() { attempts.clear(); ipAttempts.clear(); }
}
