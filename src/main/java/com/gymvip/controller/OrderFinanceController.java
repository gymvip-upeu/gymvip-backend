package com.gymvip.controller;

import com.gymvip.service.OrderFinancialReportService;
import com.gymvip.service.OrderRefundService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/v1/finance")
public class OrderFinanceController {
    private final OrderRefundService refunds;private final OrderFinancialReportService reports;
    public OrderFinanceController(OrderRefundService refunds,OrderFinancialReportService reports){this.refunds=refunds;this.reports=reports;}
    @GetMapping("/orders/{id}/refunds")
    @PreAuthorize("hasAuthority('payments.read')")
    public ResponseEntity<OrderRefundService.Detail> detail(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,Authentication auth){return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(refunds.detail(auth,organizationId,branchId,id));}
    @GetMapping("/orders/{id}/refund-candidates")
    @PreAuthorize("hasAuthority('payments.read') and hasAuthority('payments.refund') and hasAuthority('orders.dispatch')")
    public ResponseEntity<List<OrderRefundService.Candidate>> candidates(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam BigDecimal amountPen,Authentication auth){return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(refunds.candidates(auth,organizationId,branchId,id,amountPen));}
    public record RefundRequest(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,
            @NotNull @Positive @Digits(integer=10,fraction=2) BigDecimal amountPen,@NotBlank @Size(min=8,max=500) String reason,@Size(max=100) String reference,
            UUID existingMovementId,@AssertTrue boolean disbursementConfirmed) {}
    @PostMapping("/orders/{id}/refunds")
    @PreAuthorize("hasAuthority('payments.read') and hasAuthority('payments.refund') and hasAuthority('orders.dispatch')")
    public ResponseEntity<OrderRefundService.Result> record(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody RefundRequest request,Authentication auth){
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(refunds.record(auth,organizationId,branchId,id,request.requestId(),request.expectedRevision().intValueExact(),request.amountPen(),request.reason(),request.reference(),request.existingMovementId(),request.disbursementConfirmed()));
    }
    @GetMapping("/order-reports")
    @PreAuthorize("hasAuthority('payments.read') and hasAuthority('reports.read')")
    public ResponseEntity<OrderFinancialReportService.Report> report(@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate until,
            @RequestParam(defaultValue="ALL") String source,@RequestParam(defaultValue="ALL") String method,Authentication auth){return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(reports.report(auth,organizationId,branchId,from,until,source,method));}
    @GetMapping("/order-reports/export")
    @PreAuthorize("hasAuthority('payments.read') and hasAuthority('reports.read') and hasAuthority('reports.export')")
    public ResponseEntity<String> export(@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate until,
            @RequestParam(defaultValue="ALL") String source,@RequestParam(defaultValue="ALL") String method,Authentication auth){return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=reporte-pedidos.csv")
                .header(HttpHeaders.CACHE_CONTROL,"no-store").contentType(MediaType.parseMediaType("text/csv;charset=UTF-8")).body("\uFEFF"+reports.export(auth,organizationId,branchId,from,until,source,method));}
}
