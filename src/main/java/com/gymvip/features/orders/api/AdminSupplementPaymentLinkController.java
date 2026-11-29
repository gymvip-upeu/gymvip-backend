package com.gymvip.features.orders.api;

import com.gymvip.features.orders.application.SupplementPaymentLinkService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/orders")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','GERENTE_SEDE','RECEPCION','CAJERO')")
public class AdminSupplementPaymentLinkController {
    private final SupplementPaymentLinkService service;

    public AdminSupplementPaymentLinkController(SupplementPaymentLinkService service) {
        this.service = service;
    }

    @GetMapping("/{orderId}/payment-link")
    public SupplementPaymentLinkService.LinkStatus status(@PathVariable UUID orderId) {
        return service.statusForStaff(orderId);
    }
}
