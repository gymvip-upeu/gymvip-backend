package com.gymvip.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

class JwtProductionConfigurationTest {
    @ParameterizedTest
    @ValueSource(strings = {"prod", "production", "dev,prod", "metrics, production", "PRODUCTION,metrics"})
    void productionAliasesAndComposedProfilesRejectMissingOrWeakSecret(String profiles) {
        for (String secret : new String[]{"", "  ", "short", "GymVipDevSecretKeyForTestingPurposesOnlyMustBeAtLeast256Bits2026SecureKey!"}) {
            JwtService service = configured(profiles, secret);
            assertThrows(IllegalStateException.class, service::init);
        }
    }

    @Test
    void effectiveIncludedProductionProfileAlsoRequiresSecret() {
        JwtService service = configured("dev", "");
        ReflectionTestUtils.setField(service, "environment", new MockEnvironment().withProperty("spring.profiles.active", "dev"));
        MockEnvironment environment = (MockEnvironment) ReflectionTestUtils.getField(service, "environment");
        environment.setActiveProfiles("dev", "production");
        assertThrows(IllegalStateException.class, service::init);
    }

    @Test
    void effectiveDefaultProductionProfileAlsoRequiresSecret() {
        JwtService service = configured("", "");
        MockEnvironment environment = new MockEnvironment();
        environment.setDefaultProfiles("production");
        ReflectionTestUtils.setField(service, "environment", environment);
        assertThrows(IllegalStateException.class, service::init);
    }

    @Test
    void developmentFallbackAndExplicitProductionKeyRemainUsable() {
        assertDoesNotThrow(configured("dev", "")::init);
        assertDoesNotThrow(configured("production,metrics", "local-fixture-key-with-more-than-thirty-two-bytes")::init);
    }

    private JwtService configured(String profiles, String secret) {
        JwtService service = new JwtService();
        ReflectionTestUtils.setField(service, "activeProfile", profiles);
        ReflectionTestUtils.setField(service, "configuredSecret", secret);
        return service;
    }
}
