package com.gymvip.controller;

import com.gymvip.dto.MembershipQuoteRequest;
import com.gymvip.dto.MembershipSaleRequest;
import com.gymvip.dto.MembershipQuoteResponse;
import com.gymvip.dto.MembershipSaleResponse;
import com.gymvip.service.MembershipService;
import com.gymvip.service.MembershipClientScopeService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/memberships")
@PreAuthorize("hasAuthority('memberships.read')")
public class MembershipController {
    private final MembershipService service;
    private final MembershipClientScopeService clientScopes;
    public MembershipController(MembershipService service, MembershipClientScopeService clientScopes) {
        this.service = service;
        this.clientScopes = clientScopes;
    }
    @PreAuthorize("hasAuthority('payments.read') or hasAnyRole('ADMIN','GERENTE','RECEPCION','SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','CAJERO')")
    @GetMapping("/payment-methods") public List<String> methods() { return service.paymentMethods(); }
    @PostMapping("/quote") public MembershipQuoteResponse quote(@Valid @RequestBody MembershipQuoteRequest request, Authentication auth) {
        clientScopes.requireClient(request.clientId(),auth);
        return service.quote(request);
    }
    @PreAuthorize("hasAuthority('payments.create')")
    @PostMapping("/sales") public MembershipSaleResponse sell(@Valid @RequestBody MembershipSaleRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication auth) {
        clientScopes.requireClient(request.clientId(),auth);
        return service.sell(request, key, auth.getName());
    }
    @GetMapping("/clients/{clientId}/history") public List<MembershipSaleResponse> history(@PathVariable UUID clientId, Authentication auth) {
        clientScopes.requireClient(clientId,auth);
        return service.history(clientId);
    }
}
