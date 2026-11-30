package com.gymvip.features.orders.api;

import com.gymvip.features.orders.dto.SupplementOrderDtos.*;
import com.gymvip.features.orders.application.SupplementOrderService;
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
    private final com.gymvip.features.orders.application.OrderScopeGuard scope;

    public AdminOrderController(SupplementOrderService orderService, com.gymvip.features.orders.application.OrderScopeGuard scope) {
        this.orderService = orderService;
        this.scope = scope;
    }

    @GetMapping
    public List<OrderDetailDto> listOrders(@RequestParam(required = false) String status) {
        return scope.ids(status).stream().map(orderService::getOrderById).toList();
    }

    @GetMapping("/{id}")
    public OrderDetailDto getOrder(@PathVariable UUID id) {
        scope.requireOrder(id);
        return orderService.getOrderById(id);
    }

    @PostMapping("/{id}/approve-payment")
    public OrderDetailDto approvePayment(
            @PathVariable UUID id,
            @Valid @RequestBody PaymentApprovalRequest request,
            Authentication auth
    ) {
        scope.requireOrder(id);
        boolean cashOnly = auth.getAuthorities().stream()
                .noneMatch(a -> java.util.Set.of(
                        "ROLE_SUPER_ADMIN", "ROLE_ADMIN", "ROLE_ADMIN_EMPRESA",
                        "ROLE_GERENTE", "ROLE_GERENTE_GENERAL", "ROLE_GERENTE_SEDE"
                ).contains(a.getAuthority()));
        return orderService.approvePayment(id, request, auth.getName(), cashOnly);
    }

    @PostMapping("/{id}/reject-payment")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','GERENTE_SEDE')")
    public OrderDetailDto rejectPayment(
            @PathVariable UUID id,
            @Valid @RequestBody PaymentRejectionRequest request,
            Authentication auth
    ) {
        scope.requireOrder(id);
        return orderService.rejectPayment(id, request, auth.getName());
    }

    @PostMapping("/{id}/ready-for-pickup")
    public OrderDetailDto markReadyForPickup(@PathVariable UUID id, Authentication auth) {
        scope.requireOrder(id);
        return orderService.markReadyForPickup(id, auth.getName());
    }

    @GetMapping("/pickup/{token}")
    public PickupTicketDto inspectPickupToken(@PathVariable String token) {
        scope.requireToken(token);
        return orderService.inspectPickupToken(token);
    }

    @PostMapping("/pickup/{token}/deliver")
    public OrderDetailDto deliverOrder(
            @PathVariable String token,
            @RequestBody(required = false) DeliverOrderRequest request,
            Authentication auth
    ) {
        scope.requireToken(token);
        String notes = (request != null) ? request.verificationNotes() : null;
        return orderService.fulfillOrderDelivery(token, auth.getName(), notes);
    }

    @PostMapping("/cleanup-expired")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> cleanupExpiredReservations() {
        int releasedCount = orderService.releaseExpiredReservations();
        return ResponseEntity.ok(Map.of("releasedCount", releasedCount, "status", "SUCCESS"));
    }
}
