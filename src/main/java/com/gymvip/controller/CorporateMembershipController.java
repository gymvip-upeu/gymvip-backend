package com.gymvip.controller;

import com.gymvip.service.CorporateMembershipService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/memberships/clients/{clientId}/access/periods/{periodId}/corporate")
public class CorporateMembershipController {
    private final CorporateMembershipService service;
    public CorporateMembershipController(CorporateMembershipService service){this.service=service;}
    public record Create(@NotNull UUID requestId,@NotBlank @Pattern(regexp="[0-9]{11}") String sponsorRuc,@NotBlank @Size(max=160) String sponsorName) {}
    public record Nominate(@NotNull UUID beneficiaryClientId,@NotNull @AssertTrue Boolean consentConfirmed,
        @NotNull @Positive @Digits(integer=19,fraction=0) @DecimalMax("9223372036854775806") BigDecimal expectedRevision) {}
    public record Revoke(@NotNull @Positive @Digits(integer=19,fraction=0) @DecimalMax("9223372036854775806") BigDecimal expectedRevision) {}
    @GetMapping @PreAuthorize("hasAuthority('memberships.read')")
    public CorporateMembershipService.Summary read(Authentication auth,@PathVariable UUID clientId,@PathVariable UUID periodId,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId){return service.summary(auth,organizationId,branchId,clientId,periodId);}
    @PostMapping @PreAuthorize("hasAuthority('memberships.create')")
    public CorporateMembershipService.Summary create(Authentication auth,@PathVariable UUID clientId,@PathVariable UUID periodId,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody Create body){return service.create(auth,organizationId,branchId,clientId,periodId,body.requestId(),body.sponsorRuc(),body.sponsorName());}
    @PostMapping("/beneficiaries") @PreAuthorize("hasAuthority('memberships.create')")
    public CorporateMembershipService.Summary nominate(Authentication auth,@PathVariable UUID clientId,@PathVariable UUID periodId,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody Nominate body){return service.nominate(auth,organizationId,branchId,clientId,periodId,body.beneficiaryClientId(),body.consentConfirmed(),body.expectedRevision().longValueExact());}
    @PostMapping("/beneficiaries/{beneficiaryId}/revoke") @PreAuthorize("hasAuthority('memberships.create')")
    public CorporateMembershipService.Summary revoke(Authentication auth,@PathVariable UUID clientId,@PathVariable UUID periodId,@PathVariable UUID beneficiaryId,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody Revoke body){return service.revoke(auth,organizationId,branchId,clientId,periodId,beneficiaryId,body.expectedRevision().longValueExact());}
}
