package com.gymvip.features.memberships.api;

import com.gymvip.features.memberships.application.DirectoryMembershipService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController
public class DirectoryMembershipController {
    private final DirectoryMembershipService service;
    public DirectoryMembershipController(DirectoryMembershipService service) { this.service=service; }
    @GetMapping("/api/v1/public/branches/{id}/membership-plans")
    public List<DirectoryMembershipService.PlanChoice> plans(@PathVariable UUID id) { return service.plans(id); }
    @PostMapping("/api/v1/directory/membership-intents")
    @PreAuthorize("hasRole('CLIENTE')")
    public DirectoryMembershipService.Intent create(Authentication auth,@RequestBody DirectoryMembershipService.Create request) {
        return service.create(auth.getName(),request);
    }
    @GetMapping("/api/v1/directory/membership-intents/{id}")
    @PreAuthorize("hasRole('CLIENTE')")
    public DirectoryMembershipService.Intent status(Authentication auth,@PathVariable UUID id) { return service.status(auth.getName(),id); }
    @GetMapping("/api/v1/directory/membership-intents/current")
    @PreAuthorize("hasRole('CLIENTE')")
    public org.springframework.http.ResponseEntity<DirectoryMembershipService.Intent> current(Authentication auth) {
        var intent=service.current(auth.getName());
        return intent==null?org.springframework.http.ResponseEntity.noContent().build():org.springframework.http.ResponseEntity.ok(intent);
    }
}
