package com.gymvip.features.auth.application;

import com.gymvip.features.auth.dto.LoginRequest;
import com.gymvip.features.auth.dto.AuthResponse;

public interface AuthService {
    AuthResponse login(LoginRequest request, String ipAddress, String userAgent);
    AuthResponse verifyMfaLogin(String challengeToken, String code, String ipAddress, String userAgent);
    void logout(String token);
    void revokeOtherSessions(String token);
    void revokeAllSessions(String token);
}
