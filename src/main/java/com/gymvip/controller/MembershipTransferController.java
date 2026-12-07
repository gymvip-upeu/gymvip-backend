package com.gymvip.controller;

import com.gymvip.dto.MembershipTransfer.*;
import com.gymvip.service.MembershipTransferService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@PreAuthorize("hasAuthority('memberships.renew')")
public class MembershipTransferController {
    private final MembershipTransferService service;
    public MembershipTransferController(MembershipTransferService service){this.service=service;}
    @GetMapping("/api/v1/membership-transfers")
    public List<Transfer> list(@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,Authentication auth){return service.list(auth.getName(),organizationId,branchId);}
    @PostMapping("/api/v1/membership-transfers/{id}/decision")
    public Transfer decide(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody Decision decision,Authentication auth){return service.decide(auth.getName(),organizationId,branchId,id,decision);}
    @GetMapping("/api/v1/plans/{id}/transfer-policy")
    @PreAuthorize("hasAuthority('plans.read')")
    public Policy policy(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,Authentication auth){return service.policy(auth.getName(),organizationId,id);}
    @PatchMapping("/api/v1/plans/{id}/transfer-policy")
    @PreAuthorize("hasAuthority('plans.manage')")
    public Policy policy(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@Valid @RequestBody PolicyChange change,Authentication auth){return service.setPolicy(auth.getName(),organizationId,id,change);}
}
