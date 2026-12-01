package com.gymvip.security;

import com.gymvip.exception.TooManyRequestsException;
import com.gymvip.service.PasswordResetServiceImpl;
import com.gymvip.dto.PasswordResetRequest;
import com.gymvip.integration.CommsServiceClient;
import com.gymvip.service.AuditService;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.AuditEventRepository;
import com.gymvip.repository.ClientRepository;
import com.gymvip.repository.CoverageRepository;
import com.gymvip.repository.DocumentRepository;
import com.gymvip.repository.FaqRepository;
import com.gymvip.repository.MembershipRepository;
import com.gymvip.repository.PasswordResetTokenRepository;
import com.gymvip.repository.PlanRepository;
import com.gymvip.repository.PlanVersionRepository;
import com.gymvip.repository.SessionRepository;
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
