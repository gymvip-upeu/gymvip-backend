package com.gymvip.controller;

import com.gymvip.service.OwnMembershipAccessService;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/member-app/membership-access")
public class OwnMembershipAccessController {
    private final OwnMembershipAccessService service;
    public OwnMembershipAccessController(OwnMembershipAccessService service){this.service=service;}
    @GetMapping
    @PreAuthorize("hasRole('CLIENTE')")
    public ResponseEntity<OwnMembershipAccessService.Summary> summary(Authentication auth){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.summary(auth));}
}
