package com.gymvip.features.auth.api;

import com.gymvip.features.auth.application.DelegatedRecoveryService;
import com.gymvip.features.auth.dto.PasswordResetResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/security")
@PreAuthorize("isAuthenticated()")
public class DelegatedRecoveryController {
    private final DelegatedRecoveryService service;
    public DelegatedRecoveryController(DelegatedRecoveryService service) {this.service=service;}
    public record Recovery(@NotBlank @Size(max=200) String password,@NotBlank @Size(min=8,max=800) String reason) {
        @Override public String toString(){return "Recovery[datos privados omitidos]";}
    }
    @PostMapping("/accounts/{id}/recovery")
    public ResponseEntity<PasswordResetResponse> recover(Authentication auth,@PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody Recovery request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.request(auth.getName(),id,organizationId,branchId,request.password(),request.reason()));
    }
    @PostMapping("/members/{id}/recovery")
    public ResponseEntity<PasswordResetResponse> recoverMember(Authentication auth,@PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody Recovery request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.requestMember(auth.getName(),id,organizationId,branchId,request.password(),request.reason()));
    }
}
