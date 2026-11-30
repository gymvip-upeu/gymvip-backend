package com.gymvip.features.auth.api;

import com.gymvip.features.auth.application.OwnEmailChangeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/me/email-change")
@PreAuthorize("isAuthenticated()")
public class OwnEmailChangeController {
    private final OwnEmailChangeService service;
    public OwnEmailChangeController(OwnEmailChangeService service) { this.service=service; }
    public record Start(@Email @NotBlank @Size(max=150) String newEmail,@NotBlank @Size(max=200) String password) {
        @Override public String toString() {return "Start[datos privados omitidos]";}
    }
    public record Confirm(@NotBlank @Pattern(regexp="[0-9]{6}") String code) {
        @Override public String toString() {return "Confirm[código omitido]";}
    }
    @PostMapping
    public ResponseEntity<OwnEmailChangeService.Challenge> start(Authentication auth,@Valid @RequestBody Start request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.start(auth.getName(),request.newEmail(),request.password()));
    }
    @PostMapping("/{id}/confirm")
    public ResponseEntity<Map<String,Boolean>> confirm(Authentication auth,@PathVariable UUID id,@Valid @RequestBody Confirm request) {
        service.confirm(auth.getName(),id,request.code());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("reauthenticationRequired",true));
    }
}
