package com.gymvip.saas;

import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SaasPlatformRepository;
import com.gymvip.service.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SaasLicensePolicyTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final UUID organization = UUID.randomUUID();
    private final SaasPlatformRepository licenses = spy(new SaasPlatformRepository(jdbc,
            mock(AccountRepository.class), mock(PasswordEncoder.class), mock(AuditService.class)));
    private Object[] written;

    @BeforeEach void setup() {
        when(jdbc.queryForMap(anyString(), eq("PRO"))).thenReturn(Map.of(
                "id", UUID.randomUUID(), "max_branches", 5, "max_users", 35, "included_modules_json", "[]"));
        when(jdbc.queryForList(anyString(), eq(organization))).thenReturn(List.of());
        doReturn(List.of(Map.of("organizationId", organization))).when(licenses).listLicenses();
        doAnswer(call -> { written = (Object[]) call.getRawArguments()[1]; return 1; })
                .when(jdbc).update(anyString(), any(Object[].class));
    }

    @Test void trialNeverRenewsEvenWhenRequested() {
        save("TRIAL", true, null);
        assertEquals(false, written[5]);
    }

    @Test void trialWithNoRenewalChoiceDoesNotRenewAndDefaultsToFourteenDays() {
        LocalDate before = LocalDate.now().plusDays(14);
        save("TRIAL", null, null);
        assertEquals(false, written[5]);
        LocalDate expiry = ((Date) written[4]).toLocalDate();
        assertFalse(expiry.isBefore(before));
        assertFalse(expiry.isAfter(LocalDate.now().plusDays(14)));
    }

    @Test void newLicenseDoesNotOptIntoRenewalImplicitly() {
        save("ACTIVA", null, null);
        assertEquals(false, written[5]);
    }

    @Test void leavingTrialWithoutExplicitChoicePreservesNoRenewal() {
        existing(false);
        save("ACTIVA", null, null);
        assertEquals(false, written[5]);
        assertEquals(9, written[6]);
        assertEquals(70, written[7]);
    }

    @Test void commercialLicensePreservesExistingExplicitRenewal() {
        existing(true);
        save("SUSPENDIDA", null, null);
        assertEquals(true, written[5]);
    }

    @Test void enteringTrialOverridesExistingRenewal() {
        existing(true);
        save("TRIAL", true, null);
        assertEquals(false, written[5]);
    }

    @Test void explicitCommercialRenewalAndExpiryAreRespected() {
        LocalDate expiry = LocalDate.now().plusDays(42);
        save("ACTIVA", true, expiry);
        assertEquals(true, written[5]);
        assertEquals(Date.valueOf(expiry), written[4]);
        assertEquals(5, written[6]);
        assertEquals(35, written[7]);
    }

    @Test void explicitTrialExpiryDoesNotEnableRenewal() {
        LocalDate expiry = LocalDate.now().plusDays(7);
        save("TRIAL", true, expiry);
        assertEquals(Date.valueOf(expiry), written[4]);
        assertEquals(false, written[5]);
    }

    private void existing(boolean renewal) {
        when(jdbc.queryForList(anyString(), eq(organization))).thenReturn(List.of(
                Map.of("max_branches", 9, "max_users", 70, "auto_renew", renewal)));
    }

    private void save(String status, Boolean renewal, LocalDate expiry) {
        licenses.upsertLicense(organization, "PRO", status, expiry, null, null, renewal, "QA", "qa@example.test");
        assertNotNull(written);
    }
}
