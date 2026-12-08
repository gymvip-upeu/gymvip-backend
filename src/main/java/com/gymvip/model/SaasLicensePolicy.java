package com.gymvip.model;

import java.time.LocalDate;

/** License metadata only. This policy neither schedules nor authorizes a charge. */
public final class SaasLicensePolicy {
    public static final int DEFAULT_TRIAL_DAYS = 14;

    private SaasLicensePolicy() { }

    public static boolean autoRenew(String status, Boolean requested, Boolean current) {
        if ("TRIAL".equals(status)) return false;
        return requested != null ? requested : Boolean.TRUE.equals(current);
    }

    public static LocalDate expiresAt(String status, LocalDate requested, LocalDate today) {
        return requested != null ? requested : today.plusDays("TRIAL".equals(status) ? DEFAULT_TRIAL_DAYS : 30);
    }

    public record TrialPolicy(int defaultDurationDays, String startsAt, boolean approvalRequired,
                              boolean contactActivationRequired, boolean automaticRenewal) { }

    public static TrialPolicy publicTrialPolicy() {
        return new TrialPolicy(DEFAULT_TRIAL_DAYS, "LICENSE_CREATION", true, true, false);
    }
}
