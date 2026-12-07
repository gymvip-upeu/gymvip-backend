package com.gymvip.controller;

import com.gymvip.dto.MembershipTransfer.*;
import com.gymvip.service.MembershipTransferService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/member/membership-transfers")
@PreAuthorize("hasRole('CLIENTE')")
public class MemberMembershipTransferController {
    private final MembershipTransferService service;
    public MemberMembershipTransferController(MembershipTransferService service){this.service=service;}
    @GetMapping("/eligibility") public Eligibility eligibility(Authentication auth){return service.eligibility(auth.getName());}
    @GetMapping public List<Transfer> history(Authentication auth){return service.ownHistory(auth.getName());}
    @PostMapping public Transfer submit(@Valid @RequestBody Create request,Authentication auth){return service.submit(auth.getName(),request);}
    @PostMapping("/{id}/cancel") public Transfer cancel(@PathVariable UUID id,Authentication auth){return service.cancel(auth.getName(),id);}
}
