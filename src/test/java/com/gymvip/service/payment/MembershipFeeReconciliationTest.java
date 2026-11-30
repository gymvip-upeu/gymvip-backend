package com.gymvip.service.payment;

import com.gymvip.features.payments.application.CulqiClient;
import com.gymvip.features.payments.application.MembershipFinancialService;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MembershipFeeReconciliationTest {
    @Test void invalidCostsAreRejectedBeforeAnyFinancialReadOrWrite() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        TenantScopeResolver scope=mock(TenantScopeResolver.class);
        AuditService audit=mock(AuditService.class);
        var service=new MembershipFinancialService(jdbc,scope,audit,mock(CulqiClient.class));
        UUID payment=UUID.randomUUID();
        for(BigDecimal fee:new BigDecimal[]{null,new BigDecimal("-0.01"),new BigDecimal("0.001")}) {
            assertThrows(IllegalArgumentException.class,()->service.reconcileFee("operator@example.test",payment,fee,"BANK-REFERENCE-001"));
        }
        verifyNoInteractions(jdbc,scope,audit);
    }
}
