package com.gymvip.security;

import com.gymvip.exception.InvalidCredentialsException;
import com.gymvip.features.auth.api.AuthController;
import com.gymvip.features.auth.application.AuthService;
import com.gymvip.features.auth.dto.LoginRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import java.time.Clock;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginIpBudgetTest {
    @Test
    void changingIdentifiersAndForgedForwardedHeadersCannotBypassIpBudget() {
        AuthService service = mock(AuthService.class);
        when(service.login(any(), anyString(), nullable(String.class))).thenThrow(new InvalidCredentialsException("invalid"));
        var limiter = new LoginRateLimiterService(Clock.systemUTC(), 100, 10);
        var controller = new AuthController(service, limiter);
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.5");
        for (int i = 0; i < 10; i++) {
            request.removeHeader("X-Forwarded-For");
            request.addHeader("X-Forwarded-For", "198.51.100." + i);
            int identity = i;
            assertThrows(InvalidCredentialsException.class, () -> controller.login(new LoginRequest("user" + identity + "@example.test", "wrong"), request));
        }
        assertEquals(429, controller.login(new LoginRequest("fresh@example.test", "wrong"), request).getStatusCode().value());
        assertTrue(limiter.isIpBlocked("192.0.2.5"));
        assertFalse(limiter.isIpBlocked("192.0.2.6"));
    }

    @Test
    void oneBlockedAccountDoesNotExhaustNatBudgetAndSuccessCannotEraseIpFailures() {
        var limiter = new LoginRateLimiterService();
        String key = limiter.resolveAttemptKey("192.0.2.5", "one@example.test");
        for (int i = 0; i < 5; i++) { limiter.recordFailedAttempt(key); limiter.recordIpFailure("192.0.2.5"); }
        assertTrue(limiter.isBlocked(key));
        assertFalse(limiter.isBlocked(limiter.resolveAttemptKey("192.0.2.5", "two@example.test")));
        assertFalse(limiter.isIpBlocked("192.0.2.5"));
        limiter.recordSuccessfulAttempt(key);
        for (int i = 5; i < 120; i++) limiter.recordIpFailure("192.0.2.5");
        assertTrue(limiter.isIpBlocked("192.0.2.5"));
    }
}
