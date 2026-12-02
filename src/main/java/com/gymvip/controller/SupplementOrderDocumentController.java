package com.gymvip.controller;

import com.gymvip.security.OrderScopeGuard;
import com.gymvip.service.SupplementOrderDocumentService;
import com.gymvip.service.SupplementOrderDocumentService.PaymentReceipt;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@RestController
public class SupplementOrderDocumentController {
    private final SupplementOrderDocumentService documents;
    private final OrderScopeGuard scope;
    public SupplementOrderDocumentController(SupplementOrderDocumentService documents,OrderScopeGuard scope) {
        this.documents=documents;this.scope=scope;
    }
    @GetMapping("/api/v1/member-app/orders/{id}/payment-receipt")
    @PreAuthorize("hasRole('CLIENTE')")
    public PaymentReceipt own(@PathVariable UUID id,Authentication auth) { return documents.ownReceipt(auth.getName(),id); }

    @GetMapping(value="/api/v1/member-app/orders/{id}/payment-receipt.html",produces=MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasRole('CLIENTE')")
    public ResponseEntity<String> ownDownload(@PathVariable UUID id,Authentication auth) { return download(documents.ownReceipt(auth.getName(),id)); }

    @GetMapping("/api/v1/admin/orders/{id}/payment-receipt")
    @PreAuthorize("hasAuthority('orders.dispatch')")
    public PaymentReceipt staff(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scope.requireOrder(id,organizationId,branchId);return documents.staffReceipt(id);
    }
    @GetMapping(value="/api/v1/admin/orders/{id}/payment-receipt.html",produces=MediaType.TEXT_HTML_VALUE)
    @PreAuthorize("hasAuthority('orders.dispatch')")
    public ResponseEntity<String> staffDownload(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scope.requireOrder(id,organizationId,branchId);return download(documents.staffReceipt(id));
    }
    private ResponseEntity<String> download(PaymentReceipt receipt) {
        return ResponseEntity.ok().contentType(new MediaType("text","html",StandardCharsets.UTF_8))
            .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .header("Content-Security-Policy","default-src 'none'; style-src 'unsafe-inline'; sandbox")
            .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"constancia-interna.html\"")
            .body(SupplementOrderDocumentService.printable(receipt));
    }
}
