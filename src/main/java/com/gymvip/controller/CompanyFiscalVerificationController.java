package com.gymvip.controller;

import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.service.CompanyFiscalVerificationService;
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
        return ResponseEntity.status(ApiPeruDevRucClient.status(result)).cacheControl(org.springframework.http.CacheControl.noStore()).body(result);
    }

    @GetMapping("/fiscal-checks")
    public ResponseEntity<List<Map<String, Object>>> history(Authentication auth, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(verification.history(auth.getName(), id));
    }
}
