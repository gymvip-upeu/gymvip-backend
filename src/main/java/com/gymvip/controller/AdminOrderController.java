package com.gymvip.controller;

import com.gymvip.dto.SupplementOrderDtos.*;
import com.gymvip.service.SupplementOrderService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/orders")
@PreAuthorize("hasAuthority('orders.dispatch')")
public class AdminOrderController {

    private final SupplementOrderService orderService;
    private final com.gymvip.security.OrderScopeGuard scope;

    public AdminOrderController(SupplementOrderService orderService, com.gymvip.security.OrderScopeGuard scope) {
        this.orderService = orderService;
        this.scope = scope;
    }

    @GetMapping
    public List<OrderDetailDto> listOrders(@RequestParam(required = false) String status,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        return scope.ids(status,organizationId,branchId).stream().map(orderService::getOrderById).toList();
    }

    @GetMapping("/{id}")
    public OrderDetailDto getOrder(@PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scope.requireOrder(id,organizationId,branchId);
        return orderService.getOrderById(id);
    }

    @PostMapping("/{id}/approve-payment")
    @PreAuthorize("hasAuthority('orders.dispatch') and hasAuthority('payments.read') and hasAuthority('payments.create') and !hasAnyRole('SUPER_ADMIN','SOPORTE_PLATAFORMA')")
    public OrderDetailDto approvePayment(
            @PathVariable UUID id,
            @Valid @RequestBody PaymentApprovalRequest request,
            Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId
    ) {
        scope.requirePaymentOrder(id,organizationId,branchId);
        boolean cashOnly = auth.getAuthorities().stream()
                .noneMatch(a -> java.util.Set.of(
                        "ROLE_SUPER_ADMIN", "ROLE_ADMIN", "ROLE_ADMIN_EMPRESA",
                        "ROLE_GERENTE", "ROLE_GERENTE_GENERAL", "ROLE_GERENTE_SEDE"
                ).contains(a.getAuthority()));
        return orderService.approvePayment(id, request, auth.getName(), cashOnly);
    }

    @PostMapping("/{id}/reject-payment")
    @PreAuthorize("hasAuthority('orders.dispatch') and hasAuthority('payments.read') and hasAuthority('payments.create') and hasAnyRole('ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','GERENTE_SEDE') and !hasAnyRole('SUPER_ADMIN','SOPORTE_PLATAFORMA')")
    public OrderDetailDto rejectPayment(
            @PathVariable UUID id,
            @Valid @RequestBody PaymentRejectionRequest request,
            Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId
    ) {
        scope.requirePaymentOrder(id,organizationId,branchId);
        return orderService.rejectPayment(id, request, auth.getName());
    }

    @PostMapping("/{id}/ready-for-pickup")
    @PreAuthorize("hasAuthority('orders.dispatch') and !hasAnyRole('SUPER_ADMIN','SOPORTE_PLATAFORMA')")
    public OrderDetailDto markReadyForPickup(@PathVariable UUID id, Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scope.requireOrder(id,organizationId,branchId);
        return orderService.markReadyForPickup(id, auth.getName());
    }

    @GetMapping("/pickup/{token}")
    public PickupTicketDto inspectPickupToken(@PathVariable String token,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scope.requireToken(token,organizationId,branchId);
        return orderService.inspectPickupToken(token);
    }

    @PostMapping("/pickup/{token}/deliver")
    @PreAuthorize("hasAuthority('orders.dispatch') and !hasAnyRole('SUPER_ADMIN','SOPORTE_PLATAFORMA')")
    public OrderDetailDto deliverOrder(
            @PathVariable String token,
            @RequestBody(required = false) DeliverOrderRequest request,
            Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId
    ) {
        scope.requireToken(token,organizationId,branchId);
        String notes = (request != null) ? request.verificationNotes() : null;
        return orderService.fulfillOrderDelivery(token, auth.getName(), notes);
    }

    @PostMapping("/cleanup-expired")
    @PreAuthorize("hasAuthority('orders.dispatch') and !hasAnyRole('SUPER_ADMIN','SOPORTE_PLATAFORMA')")
    public ResponseEntity<Map<String, Object>> cleanupExpiredReservations(
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        int releasedCount = orderService.releaseExpiredReservations(scope.scope(organizationId,branchId));
        return ResponseEntity.ok(Map.of("releasedCount", releasedCount, "status", "SUCCESS"));
    }
}
