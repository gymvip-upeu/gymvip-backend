package com.gymvip.features.privacy.application;

import java.util.Set;

/** A public intake is never proof of identity or authorization to erase an account. */
public final class PrivacyRequestPolicy {
    private PrivacyRequestPolicy() {}
    public static final Set<String> STATES = Set.of("RECEIVED", "IDENTITY_PENDING", "UNDER_REVIEW", "ANSWERED", "REJECTED");
    public static void check(String current, String next, String verification, String response) {
        if (!STATES.contains(next) || Set.of("ANSWERED", "REJECTED").contains(current) || current.equals(next))
            throw new IllegalArgumentException("Transición de solicitud no permitida");
        boolean allowed = switch (current) {
            case "RECEIVED" -> Set.of("IDENTITY_PENDING", "UNDER_REVIEW", "REJECTED").contains(next);
            case "IDENTITY_PENDING" -> Set.of("UNDER_REVIEW", "REJECTED").contains(next);
            case "UNDER_REVIEW" -> Set.of("ANSWERED", "REJECTED").contains(next);
            default -> false;
        };
        if (!allowed) throw new IllegalArgumentException("Transición de solicitud no permitida");
        if (Set.of("UNDER_REVIEW", "ANSWERED").contains(next) && (verification == null || verification.trim().length() < 8))
            throw new IllegalArgumentException("Registre la referencia de verificación de identidad");
        if (Set.of("ANSWERED", "REJECTED").contains(next) && (response == null || response.trim().length() < 8))
            throw new IllegalArgumentException("Registre la referencia de respuesta enviada");
    }
}
