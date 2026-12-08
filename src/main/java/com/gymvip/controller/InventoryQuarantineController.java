package com.gymvip.controller;

import com.gymvip.service.InventoryQuarantineService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/inventory/quarantine")
public class InventoryQuarantineController {
    private final InventoryQuarantineService service;
    public InventoryQuarantineController(InventoryQuarantineService service){this.service=service;}
    @GetMapping
    @PreAuthorize("hasAuthority('inventory.read')")
    public ResponseEntity<InventoryQuarantineService.Page> list(@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,
            @RequestParam(defaultValue="OPEN") String state,@RequestParam(defaultValue="") String query,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size,Authentication auth){
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(service.list(auth,organizationId,branchId,state,query,page,size));
    }
    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('inventory.read')")
    public ResponseEntity<InventoryQuarantineService.Detail> detail(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,Authentication auth){return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(service.detail(auth,organizationId,branchId,id));}
    public record Review(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,
            @NotBlank String action,@NotNull @Positive @DecimalMax("2147483647") @Digits(integer=10,fraction=0) BigDecimal quantity,
            @NotBlank @Size(min=8,max=500) String reason,@NotBlank @Size(min=8,max=100) String reference,@AssertTrue boolean inspected,boolean eligibleForSale) {}
    @PostMapping("/{id}/reviews")
    @PreAuthorize("hasAuthority('inventory.read') and hasAuthority('inventory.adjust')")
    public ResponseEntity<InventoryQuarantineService.Result> review(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Review request,Authentication auth){return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store")
        .body(service.review(auth,organizationId,branchId,id,request.requestId(),request.expectedRevision().intValueExact(),request.action(),request.quantity().intValueExact(),request.reason(),request.reference(),request.inspected(),request.eligibleForSale()));}
}
