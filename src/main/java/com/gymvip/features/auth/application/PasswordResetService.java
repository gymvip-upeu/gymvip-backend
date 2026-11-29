package com.gymvip.features.auth.application;

import com.gymvip.features.auth.dto.PasswordResetConfirmRequest;
import com.gymvip.features.auth.dto.PasswordResetRequest;
import com.gymvip.features.auth.dto.PasswordResetConfirmResponse;
import com.gymvip.features.auth.dto.PasswordResetResponse;

public interface PasswordResetService {

    PasswordResetResponse requestReset(PasswordResetRequest request, String ipAddress);

    PasswordResetResponse requestOwnReset(String actor, String ipAddress);

    PasswordResetConfirmResponse confirmReset(PasswordResetConfirmRequest request, String ipAddress);
}
