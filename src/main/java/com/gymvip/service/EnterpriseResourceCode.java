package com.gymvip.service;

import java.util.Locale;
import java.util.UUID;

public enum EnterpriseResourceCode {
    BRANCH("sede-"), ASSET("ACT-");

    private final String prefix;

    EnterpriseResourceCode(String prefix) { this.prefix = prefix; }

    public String resolve(String supplied, UUID recordId) {
        String code = supplied == null || supplied.isBlank() ? prefix + recordId.toString().replace("-", "") : supplied.trim();
        code = this == BRANCH ? code.toLowerCase(Locale.ROOT) : code.toUpperCase(Locale.ROOT);
        if (code.codePointCount(0,code.length()) > 60) throw new IllegalArgumentException("El código admite hasta 60 caracteres.");
        return code;
    }
}
