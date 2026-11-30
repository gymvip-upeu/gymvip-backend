package com.gymvip.security;

import com.gymvip.exception.TooManyRequestsException;
import com.gymvip.features.auth.application.impl.PasswordResetServiceImpl;
import com.gymvip.features.auth.dto.PasswordResetRequest;
import com.gymvip.features.communications.application.CommsServiceClient;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PasswordResetBudgetUnitTest {
    @Test
    void rotatingIpsCannotBypassAccountBudget() {
        var service = service();
        for (int i = 0; i < 3; i++) assertNotNull(service.requestReset(new PasswordResetRequest("fixture@example.test"), "192.0.2." + i));
        assertThrows(TooManyRequestsException.class, () -> service.requestReset(new PasswordResetRequest("fixture@example.test"), "192.0.2.99"));
    }

    @Test
    void rotatingAccountsCannotBypassIpBudget() {
        var service = service();
        for (int i = 0; i < 30; i++) assertNotNull(service.requestReset(new PasswordResetRequest("fixture" + i + "@example.test"), "192.0.2.5"));
        assertThrows(TooManyRequestsException.class, () -> service.requestReset(new PasswordResetRequest("fresh@example.test"), "192.0.2.5"));
        assertNotNull(service.requestReset(new PasswordResetRequest("fresh@example.test"), "192.0.2.6"));
    }

    private PasswordResetServiceImpl service() {
        return new PasswordResetServiceImpl(mock(AccountRepository.class), mock(SessionRepository.class),
                mock(PasswordResetTokenRepository.class), mock(PasswordEncoder.class), mock(AuditService.class),
                mock(CommsServiceClient.class), "https://example.test/reset");
    }
}
