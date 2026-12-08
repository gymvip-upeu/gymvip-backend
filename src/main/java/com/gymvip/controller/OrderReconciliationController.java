package com.gymvip.controller;

import com.gymvip.service.OrderReconciliationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/finance/order-reconciliation")
@PreAuthorize("hasAuthority('payments.read')")
public class OrderReconciliationController {
    private final OrderReconciliationService service;
    public OrderReconciliationController(OrderReconciliationService service){this.service=service;}
    @GetMapping
    public OrderReconciliationService.Page list(@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,
            @RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate until,
            @RequestParam(defaultValue="ALL") String state,@RequestParam(defaultValue="ALL") String source,@RequestParam(defaultValue="") String query,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size,Authentication auth) {
        return service.list(auth,organizationId,branchId,from,until,state,source,query,page,size);
    }
    @GetMapping("/{id}")
    public OrderReconciliationService.Detail detail(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,Authentication auth) {
        return service.detail(auth,organizationId,branchId,id);
    }
    @GetMapping("/{id}/manual-candidates")
    @PreAuthorize("hasAuthority('payments.read') and hasAuthority('orders.dispatch')")
    public List<OrderReconciliationService.Candidate> candidates(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,Authentication auth) {
        return service.candidates(auth,organizationId,branchId,id);
    }
    public record Link(@NotNull UUID requestId,@NotNull UUID movementId,
            @NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,@NotBlank @Size(min=5,max=250) String reason) {}
    @PostMapping("/{id}/link-manual")
    @PreAuthorize("hasAuthority('payments.read') and hasAuthority('payments.create') and hasAuthority('orders.dispatch')")
    public OrderReconciliationService.LinkResult link(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Link request,Authentication auth) {
        return service.link(auth,organizationId,branchId,id,request.requestId(),request.movementId(),request.expectedRevision().intValueExact(),request.reason());
    }
}
