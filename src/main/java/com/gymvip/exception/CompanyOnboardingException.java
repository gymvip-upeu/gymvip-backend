package com.gymvip.exception;

import org.springframework.http.HttpStatus;

public class CompanyOnboardingException extends RuntimeException {
    private final String code;
    private final HttpStatus status;

    public CompanyOnboardingException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public String code() { return code; }
    public HttpStatus status() { return status; }
}
