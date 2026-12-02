package com.gymvip.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.gymvip.service.SupplementPaymentLinkService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

/** Only this signed webhook is public. It cannot trust a browser return URL or callback amount. */
@RestController
@RequestMapping("/api/v1/payments/mercadopago")
public class MercadoPagoWebhookController {
    private final SupplementPaymentLinkService payments;
    public MercadoPagoWebhookController(SupplementPaymentLinkService payments) { this.payments=payments; }

    @PostMapping("/{organizationId}/webhook")
    public ResponseEntity<Void> receive(@PathVariable UUID organizationId,
            @RequestParam(name="data.id") String paymentId,
            @RequestHeader(name="x-request-id",required=false) String requestId,
            @RequestHeader(name="x-signature",required=false) String signature,
            @RequestBody JsonNode notification) {
        payments.processMercadoPagoEvent(organizationId,paymentId,requestId,signature,notification);
        return ResponseEntity.ok().build();
    }
}
