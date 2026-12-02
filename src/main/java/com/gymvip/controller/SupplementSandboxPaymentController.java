package com.gymvip.controller;

import com.gymvip.security.OrderScopeGuard;
import com.gymvip.service.SupplementOrderService;
import com.gymvip.service.SupplementPaymentLinkService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
public class SupplementSandboxPaymentController {
    public record ActionRequest(@NotNull UUID requestId,@NotBlank @Size(max=500) String reason) {}
    private final SupplementPaymentLinkService payments;
    private final SupplementOrderService orders;
    private final OrderScopeGuard scope;
    public SupplementSandboxPaymentController(SupplementPaymentLinkService payments,SupplementOrderService orders,OrderScopeGuard scope) {
        this.payments=payments;this.orders=orders;this.scope=scope;
    }
    @PostMapping("/api/v1/member-app/orders/{id}/sandbox-cancel")
    @PreAuthorize("hasRole('CLIENTE')")
    public SupplementPaymentLinkService.SandboxAction ownCancel(@PathVariable UUID id,@Valid @RequestBody ActionRequest request,Authentication auth) {
        orders.getOrderForClient(auth.getName(),id);
        return payments.sandboxAction(id,request.requestId(),"CANCEL",auth.getName(),request.reason());
    }
    @PostMapping("/api/v1/admin/orders/{id}/sandbox-refund")
    @PreAuthorize("hasAuthority('payments.refund')")
    public SupplementPaymentLinkService.SandboxAction refund(@PathVariable UUID id,@Valid @RequestBody ActionRequest request,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scope.requireOrder(id,organizationId,branchId);
        return payments.sandboxAction(id,request.requestId(),"REFUND",auth.getName(),request.reason());
    }
    @PostMapping("/api/v1/admin/orders/{id}/sandbox-reconcile")
    @PreAuthorize("hasAuthority('orders.dispatch')")
    public SupplementPaymentLinkService.LinkStatus reconcile(@PathVariable UUID id,Authentication auth,
            @RequestParam(required=false) String providerOrderId,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scope.requireOrder(id,organizationId,branchId);return payments.reconcileSandbox(id,providerOrderId,auth.getName());
    }
}
