package com.gymvip.controller;

import com.gymvip.service.OrderReturnService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.*;

@RestController
@RequestMapping("/api/v1/finance/orders/{id}/return-closure")
public class OrderReturnController {
    private final OrderReturnService service;
    public OrderReturnController(OrderReturnService service){this.service=service;}
    @GetMapping
    @PreAuthorize("hasAuthority('payments.read')")
    public ResponseEntity<OrderReturnService.Detail> detail(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,Authentication auth){return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(service.detail(auth,organizationId,branchId,id));}
    public record Line(@NotNull UUID itemId,@NotBlank String disposition,@NotNull @Positive @Digits(integer=10,fraction=0) @DecimalMax("2147483647") BigDecimal quantity) {}
    public record Closure(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,
            @NotBlank String mode,@NotBlank @Size(min=8,max=500) String reason,@Size(max=100) String receivingReference,@AssertTrue boolean inspected,
            @NotNull @Size(max=600) List<@NotNull @Valid Line> lines) {}
    @PostMapping
    @PreAuthorize("hasAuthority('payments.read') and hasAuthority('payments.refund') and hasAuthority('orders.dispatch') and hasAuthority('inventory.adjust')")
    public ResponseEntity<OrderReturnService.Result> close(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Closure request,Authentication auth){
        var lines=request.lines().stream().map(line->new OrderReturnService.Line(line.itemId(),line.disposition(),line.quantity().intValueExact())).toList();
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(service.settle(auth,organizationId,branchId,id,request.requestId(),request.expectedRevision().intValueExact(),request.mode(),request.reason(),request.receivingReference(),request.inspected(),lines));
    }
}
