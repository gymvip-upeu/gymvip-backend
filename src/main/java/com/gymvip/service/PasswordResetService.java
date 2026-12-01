package com.gymvip.service;

import com.gymvip.dto.PasswordResetConfirmRequest;
import com.gymvip.dto.PasswordResetRequest;
import com.gymvip.dto.PasswordResetConfirmResponse;
import com.gymvip.dto.PasswordResetResponse;

public interface PasswordResetService {

    PasswordResetResponse requestReset(PasswordResetRequest request, String ipAddress);

    PasswordResetResponse requestOwnReset(String actor, String ipAddress);

    PasswordResetConfirmResponse confirmReset(PasswordResetConfirmRequest request, String ipAddress);
}
