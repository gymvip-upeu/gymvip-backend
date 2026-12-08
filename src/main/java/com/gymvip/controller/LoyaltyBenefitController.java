package com.gymvip.controller;

import com.gymvip.service.LoyaltyBenefitService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController
public class LoyaltyBenefitController {
    private final LoyaltyBenefitService service;
    public LoyaltyBenefitController(LoyaltyBenefitService service){this.service=service;}
    public record CatalogCommand(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,@NotBlank String action,@Size(max=100) String title,@Size(max=1000) String terms,String category,@Min(1) @Max(10000) @Digits(integer=5,fraction=0) BigDecimal pointsCost,@Min(1) @Max(10000) @Digits(integer=5,fraction=0) BigDecimal capacity,String minimumTier,LocalDate expiresOn,@NotBlank @Size(min=8,max=300) String reason,@AssertTrue boolean confirmed){LoyaltyBenefitService.CatalogCommand value(){return new LoyaltyBenefitService.CatalogCommand(requestId,expectedRevision.intValueExact(),action,title,terms,category,pointsCost==null?null:pointsCost.intValueExact(),capacity==null?null:capacity.intValueExact(),minimumTier,expiresOn,reason,confirmed);}}
    @GetMapping("/api/v1/loyalty/benefits") @PreAuthorize("hasAuthority('members.read')")
    public ResponseEntity<?> list(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam(defaultValue="0") int page){return response(service.list(auth,organizationId,branchId,page));}
    @GetMapping("/api/v1/loyalty/benefits/{id}") @PreAuthorize("hasAuthority('members.read')")
    public ResponseEntity<?> detail(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id){return response(service.detail(auth,organizationId,branchId,id));}
    @PostMapping("/api/v1/loyalty/benefits") @PreAuthorize("hasAuthority('members.update') and hasAuthority('communications.configure')")
    public ResponseEntity<?> create(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody CatalogCommand value){return response(service.catalog(auth,organizationId,branchId,null,value.value()));}
    @PostMapping("/api/v1/loyalty/benefits/{id}/commands") @PreAuthorize("hasAuthority('members.update') and hasAuthority('communications.configure')")
    public ResponseEntity<?> change(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id,@Valid @RequestBody CatalogCommand value){return response(service.catalog(auth,organizationId,branchId,id,value.value()));}
    @GetMapping("/api/v1/loyalty/benefit-requests") @PreAuthorize("hasAuthority('members.read')")
    public ResponseEntity<?> queue(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam(defaultValue="REQUESTED") String status,@RequestParam(defaultValue="0") int page){return response(service.queue(auth,organizationId,branchId,status,page));}
    public record StaffCommand(@NotNull UUID requestId,@NotBlank String action,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,@NotBlank @Size(min=8,max=300) String reason,@AssertTrue boolean confirmed){}
    @PostMapping("/api/v1/loyalty/benefit-requests/{id}/commands") @PreAuthorize("hasAuthority('members.update')")
    public ResponseEntity<?> attend(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id,@Valid @RequestBody StaffCommand value){return response(service.staffCommand(auth,organizationId,branchId,id,new LoyaltyBenefitService.StaffCommand(value.requestId(),value.action(),value.expectedRevision().intValueExact(),value.reason(),value.confirmed())));}
    @GetMapping("/api/v1/member-app/loyalty-benefits") @PreAuthorize("hasRole('CLIENTE')")
    public ResponseEntity<?> own(Authentication auth,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="0") int requestPage){return response(service.own(auth,page,requestPage));}
    public record OwnCommand(@NotNull UUID requestId,@NotBlank String action,UUID entityId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,@Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedBalanceRevision,@Size(max=3) List<String> categories,String sortOrder,Boolean onlyAffordable,@NotNull UUID expectedClientId,@NotNull UUID expectedOrganizationId,@NotNull UUID expectedBranchId,@AssertTrue boolean confirmed){}
    @PostMapping("/api/v1/member-app/loyalty-benefits/commands") @PreAuthorize("hasRole('CLIENTE')")
    public ResponseEntity<?> ownCommand(Authentication auth,@Valid @RequestBody OwnCommand v){return response(service.ownCommand(auth,new LoyaltyBenefitService.OwnCommand(v.requestId(),v.action(),v.entityId(),v.expectedRevision().intValueExact(),v.expectedBalanceRevision()==null?null:v.expectedBalanceRevision().intValueExact(),v.categories(),v.sortOrder(),v.onlyAffordable(),v.expectedClientId(),v.expectedOrganizationId(),v.expectedBranchId(),v.confirmed())));}
    private static ResponseEntity<?> response(Object value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}
