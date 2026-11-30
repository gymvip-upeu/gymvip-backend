package com.gymvip.features.members.api;

import com.gymvip.features.auth.application.PasswordResetService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MemberAccountRecoveryController {
    private final PasswordResetService service;
    @org.springframework.beans.factory.annotation.Autowired
    private com.gymvip.security.ClientIpResolver clientIpResolver = new com.gymvip.security.ClientIpResolver("");

    public MemberAccountRecoveryController(PasswordResetService service) {
        this.service = service;
    }

    @PostMapping("/api/v1/member-app/password-reset")
    @PreAuthorize("hasAnyRole('CLIENTE','ADMIN','GERENTE','RECEPCION','AUDITOR')")
    public ResponseEntity<?> request(Authentication auth, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.requestOwnReset(auth.getName(), clientIpResolver.resolve(request)));
    }
}
