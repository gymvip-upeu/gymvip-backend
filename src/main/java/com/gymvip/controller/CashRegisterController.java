package com.gymvip.controller;

import com.gymvip.service.CashRegisterService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/finance/cash-registers")
public class CashRegisterController {
    private final CashRegisterService service;
    public CashRegisterController(CashRegisterService service) { this.service=service; }
    public record Open(@NotNull UUID requestId,@NotNull @DecimalMin("0") @Digits(integer=10,fraction=2) BigDecimal openingPen,@Size(max=400) String notes) {}
    public record Movement(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,
            @NotBlank String type,@NotBlank String method,@NotNull @DecimalMin("0.01") @Digits(integer=10,fraction=2) BigDecimal amountPen,
            @NotBlank @Size(min=5,max=250) String concept,@Size(max=120) String reference) {}
    public record Close(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,
            @NotNull @DecimalMin("0") @Digits(integer=10,fraction=2) BigDecimal declaredCashPen,@Size(max=300) String reason) {}
    public record Reverse(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,
            @NotBlank @Size(min=5,max=250) String reason) {}

    @GetMapping
    @PreAuthorize("hasAuthority('payments.read')")
    public CashRegisterService.Page list(@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,Authentication auth) {
        return service.list(auth,organizationId,branchId);
    }
    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('payments.read')")
    public CashRegisterService.Detail detail(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,Authentication auth) {
        return service.detail(auth,organizationId,branchId,id);
    }
    @PostMapping("/open")
    @PreAuthorize("hasAuthority('payments.create')")
    public CashRegisterService.Result open(@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Open request,Authentication auth) {
        return service.open(auth,organizationId,branchId,request.requestId(),request.openingPen(),request.notes());
    }
    @PostMapping("/{id}/movements")
    @PreAuthorize("hasAuthority('payments.create')")
    public CashRegisterService.Result movement(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Movement request,Authentication auth) {
        return service.movement(auth,organizationId,branchId,id,request.requestId(),request.expectedRevision().intValueExact(),request.type(),request.method(),request.amountPen(),request.concept(),request.reference());
    }
    @PostMapping("/{id}/movements/{movementId}/reverse")
    @PreAuthorize("hasAuthority('payments.create')")
    public CashRegisterService.Result reverse(@PathVariable UUID id,@PathVariable UUID movementId,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Reverse request,Authentication auth) {
        return service.reverse(auth,organizationId,branchId,id,movementId,request.requestId(),request.expectedRevision().intValueExact(),request.reason());
    }
    @PostMapping("/{id}/close")
    @PreAuthorize("hasAuthority('payments.create')")
    public CashRegisterService.Result close(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Close request,Authentication auth) {
        return service.close(auth,organizationId,branchId,id,request.requestId(),request.expectedRevision().intValueExact(),request.declaredCashPen(),request.reason());
    }
    @PostMapping("/{id}/pos-orders/{orderId}/assign")
    @PreAuthorize("hasAuthority('payments.create') and hasAuthority('orders.dispatch')")
    public CashRegisterService.Result assignPos(@PathVariable UUID id,@PathVariable UUID orderId,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Reverse request,Authentication auth) {
        return service.assignPos(auth,organizationId,branchId,id,orderId,request.requestId(),request.expectedRevision().intValueExact(),request.reason());
    }
    @GetMapping("/{id}/export")
    @PreAuthorize("hasAuthority('reports.export') and hasAuthority('payments.read')")
    public ResponseEntity<String> export(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,Authentication auth) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=movimientos-caja.csv")
                .header(HttpHeaders.CACHE_CONTROL,"no-store").contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body("\uFEFF"+service.export(auth,organizationId,branchId,id));
    }
}
