package com.gymvip.features.payments.api;
import com.gymvip.features.payments.application.MembershipFinancialService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
@RestController
@RequestMapping("/api/v1/organization/financials")
public class MembershipFinancialController {
    private final MembershipFinancialService financials;
    public MembershipFinancialController(MembershipFinancialService financials) { this.financials=financials; }
    @GetMapping
    @PreAuthorize("hasAuthority('payments.read')")
    public List<Map<String,Object>> list(@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,Authentication auth) {
        return financials.list(auth.getName(),organizationId,branchId);
    }
    public record Fee(@NotNull @DecimalMin("0") @Digits(integer=10,fraction=2) BigDecimal gatewayFeePen,@NotBlank @Size(min=8,max=150) String reference) {}
    @PostMapping("/{paymentId}/reconcile-fee")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','ADMIN')")
    public void fee(@PathVariable UUID paymentId,@Valid @RequestBody Fee request,Authentication auth) {
        financials.reconcileFee(auth.getName(),paymentId,request.gatewayFeePen(),request.reference());
    }
    public record Refund(@NotNull UUID requestId,@NotNull @Positive @Digits(integer=10,fraction=2) BigDecimal amountPen,
                         @NotBlank @Size(min=8,max=500) String reason,@NotBlank @Size(min=8,max=150) String reference) {}
    @PostMapping("/{paymentId}/refunds")
    @PreAuthorize("hasAuthority('payments.refund')")
    public Map<String,Object> refund(@PathVariable UUID paymentId,@Valid @RequestBody Refund request,Authentication auth) {
        return financials.refundCash(auth.getName(),paymentId,request.requestId(),request.amountPen(),request.reason(),request.reference());
    }
}
