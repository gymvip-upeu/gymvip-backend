package com.gymvip.features.organization.api;

import com.gymvip.features.organization.application.ApiPeruDevRucClient;
import com.gymvip.features.organization.application.CompanyFiscalVerificationService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/platform/company-requests/{id}")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class CompanyFiscalVerificationController {
    private final CompanyFiscalVerificationService verification;

    public CompanyFiscalVerificationController(CompanyFiscalVerificationService verification) {
        this.verification = verification;
    }

    @PostMapping("/verify-ruc")
    public ResponseEntity<ApiPeruDevRucClient.Lookup> verify(Authentication auth, @PathVariable UUID id) {
        var result = verification.verify(auth.getName(), id);
        return ResponseEntity.status(ApiPeruDevRucClient.status(result)).body(result);
    }

    @GetMapping("/fiscal-checks")
    public List<Map<String, Object>> history(Authentication auth, @PathVariable UUID id) {
        return verification.history(auth.getName(), id);
    }
}
