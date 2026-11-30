package com.gymvip.service;

import com.gymvip.features.privacy.application.PrivacyRequestPolicy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PrivacyRequestPolicyTest {
    @Test void intakeNeverClaimsDeletionAndReviewNeedsVerification() {
        assertThrows(IllegalArgumentException.class, () -> PrivacyRequestPolicy.check("RECEIVED", "UNDER_REVIEW", "", ""));
        assertDoesNotThrow(() -> PrivacyRequestPolicy.check("RECEIVED", "IDENTITY_PENDING", "", ""));
        assertDoesNotThrow(() -> PrivacyRequestPolicy.check("IDENTITY_PENDING", "UNDER_REVIEW", "case-verified-12", ""));
        assertThrows(IllegalArgumentException.class, () -> PrivacyRequestPolicy.check("RECEIVED", "ANSWERED", "verified-12", "response-12"));
        assertThrows(IllegalArgumentException.class, () -> PrivacyRequestPolicy.check("UNDER_REVIEW", "ANSWERED", "verified-12", ""));
        assertDoesNotThrow(() -> PrivacyRequestPolicy.check("UNDER_REVIEW", "ANSWERED", "verified-12", "response-12"));
        assertThrows(IllegalArgumentException.class, () -> PrivacyRequestPolicy.check("ANSWERED", "UNDER_REVIEW", "verified-12", ""));
        assertThrows(IllegalArgumentException.class, () -> PrivacyRequestPolicy.check("RECEIVED", "DELETED", "verified-12", "response-12"));
    }
}
