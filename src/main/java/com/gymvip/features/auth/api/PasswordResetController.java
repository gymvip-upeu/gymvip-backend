package com.gymvip.features.auth.api;

import com.gymvip.features.auth.dto.PasswordResetConfirmRequest;
import com.gymvip.features.auth.dto.PasswordResetRequest;
import com.gymvip.features.auth.dto.PasswordResetConfirmResponse;
import com.gymvip.features.auth.dto.PasswordResetResponse;
import com.gymvip.features.auth.application.PasswordResetService;
import com.gymvip.security.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/password-reset")
public class PasswordResetController {

    private final PasswordResetService passwordResetService;
    @org.springframework.beans.factory.annotation.Autowired
    private ClientIpResolver clientIpResolver = new ClientIpResolver("");

    public PasswordResetController(PasswordResetService passwordResetService) {
        this.passwordResetService = passwordResetService;
    }

    @PostMapping("/request")
    public ResponseEntity<PasswordResetResponse> requestReset(
            @Valid @RequestBody PasswordResetRequest request,
            HttpServletRequest httpRequest
    ) {
        String clientIp = resolveClientIp(httpRequest);
        PasswordResetResponse response = passwordResetService.requestReset(request, clientIp);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/confirm")
    public ResponseEntity<PasswordResetConfirmResponse> confirmReset(
            @Valid @RequestBody PasswordResetConfirmRequest request,
            HttpServletRequest httpRequest
    ) {
        String clientIp = resolveClientIp(httpRequest);
        PasswordResetConfirmResponse response = passwordResetService.confirmReset(request, clientIp);
        return ResponseEntity.ok(response);
    }

    private String resolveClientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(request);
    }
}
