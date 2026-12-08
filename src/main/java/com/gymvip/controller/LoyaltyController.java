package com.gymvip.controller;

import com.gymvip.service.LoyaltyService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.List;

@RestController
public class LoyaltyController {
    private final LoyaltyService service;
    public LoyaltyController(LoyaltyService service){this.service=service;}
    public record Command(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,@NotBlank String action,Boolean enrolled,@DecimalMin("-10000") @DecimalMax("10000") @Digits(integer=5,fraction=0) BigDecimal pointsDelta,@NotBlank @Size(min=8,max=200) String reason,@Size(max=100) String reference,@AssertTrue boolean confirmed,@NotBlank String policyVersion,UUID expectedClientId,UUID expectedOrganizationId,UUID expectedBranchId){LoyaltyService.Command command(){return new LoyaltyService.Command(requestId,expectedRevision.intValueExact(),action,enrolled,pointsDelta==null?null:pointsDelta.intValueExact(),reason,reference,confirmed,policyVersion,expectedClientId,expectedOrganizationId,expectedBranchId);}}
    @GetMapping("/api/v1/member-app/loyalty") @PreAuthorize("hasRole('CLIENTE')") public ResponseEntity<LoyaltyService.Summary> own(Authentication auth){return response(service.ownSummary(auth));}
    @GetMapping("/api/v1/loyalty/clients") @PreAuthorize("hasAuthority('members.read')") public ResponseEntity<List<LoyaltyService.Candidate>> candidates(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam String query){return response(service.candidates(auth,organizationId,branchId,query));}
    @PostMapping("/api/v1/member-app/loyalty/commands") @PreAuthorize("hasRole('CLIENTE')") public ResponseEntity<LoyaltyService.Result> ownCommand(Authentication auth,@Valid @RequestBody Command input){return response(service.ownCommand(auth,input.command()));}
    @GetMapping("/api/v1/loyalty/clients/{clientId}") @PreAuthorize("hasAuthority('members.read')") public ResponseEntity<LoyaltyService.Summary> staff(Authentication auth,@PathVariable UUID clientId,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId){return response(service.staffSummary(auth,organizationId,branchId,clientId));}
    @PostMapping("/api/v1/loyalty/clients/{clientId}/commands") @PreAuthorize("hasAuthority('members.read') and hasAuthority('members.update')") public ResponseEntity<LoyaltyService.Result> staffCommand(Authentication auth,@PathVariable UUID clientId,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Command input){return response(service.staffCommand(auth,organizationId,branchId,clientId,input.command()));}
    private static <T> ResponseEntity<T> response(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}
