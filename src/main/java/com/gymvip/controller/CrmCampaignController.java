package com.gymvip.controller;

import com.gymvip.service.CrmCampaignService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@RestController
public class CrmCampaignController {
    private final CrmCampaignService service;
    public CrmCampaignController(CrmCampaignService service){this.service=service;}
    public record Command(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,@NotBlank String action,@Size(max=100) String title,@Size(max=1000) String message,String segment,LocalDate expiresOn,@NotBlank @Size(min=8,max=300) String reason,@AssertTrue boolean confirmed){CrmCampaignService.Command value(){return new CrmCampaignService.Command(requestId,expectedRevision.intValueExact(),action,title,message,segment,expiresOn,reason,confirmed);}}
    @GetMapping("/api/v1/crm/campaigns") @PreAuthorize("hasAuthority('members.read') and hasAuthority('communications.read')")
    public ResponseEntity<?> list(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam(defaultValue="0") int page){return response(service.list(auth,organizationId,branchId,page));}
    @GetMapping("/api/v1/crm/campaigns/audience") @PreAuthorize("hasAuthority('members.read') and hasAuthority('communications.read')")
    public ResponseEntity<?> audience(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam String segment){return response(service.preview(auth,organizationId,branchId,segment));}
    @GetMapping("/api/v1/crm/campaigns/{id}") @PreAuthorize("hasAuthority('members.read') and hasAuthority('communications.read')")
    public ResponseEntity<?> detail(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id){return response(service.detail(auth,organizationId,branchId,id));}
    @PostMapping("/api/v1/crm/campaigns") @PreAuthorize("hasAuthority('communications.configure')")
    public ResponseEntity<?> create(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Command input){return response(service.command(auth,organizationId,branchId,null,input.value()));}
    @PostMapping("/api/v1/crm/campaigns/{id}/commands") @PreAuthorize("hasAuthority('communications.configure')")
    public ResponseEntity<?> change(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id,@Valid @RequestBody Command input){return response(service.command(auth,organizationId,branchId,id,input.value()));}
    public record Consent(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,@NotNull Boolean enabled,@NotNull UUID expectedClientId,@NotNull UUID expectedOrganizationId,@NotNull UUID expectedBranchId,@AssertTrue boolean confirmed,@NotBlank String policyVersion){}
    @PostMapping("/api/v1/member-app/crm-campaign-consent") @PreAuthorize("hasRole('CLIENTE')")
    public ResponseEntity<?> consent(Authentication auth,@Valid @RequestBody Consent value){return response(service.consent(auth,new CrmCampaignService.Consent(value.requestId(),value.expectedRevision().intValueExact(),value.enabled(),value.expectedClientId(),value.expectedOrganizationId(),value.expectedBranchId(),value.confirmed(),value.policyVersion())));}
    private static ResponseEntity<?> response(Object value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}
