package com.gymvip.features.payments.application;

import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class MembershipFinancialService {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final AuditService audit;
    private final CulqiClient culqi;
    public MembershipFinancialService(JdbcTemplate jdbc,TenantScopeResolver scope,AuditService audit,CulqiClient culqi) {
        this.jdbc=jdbc; this.scope=scope; this.audit=audit; this.culqi=culqi;
    }
    public record Breakdown(BigDecimal listed,BigDecimal charged,BigDecimal discount,BigDecimal rate,
                            BigDecimal commission,BigDecimal gatewayFee,BigDecimal net) {}
    public static Breakdown calculate(BigDecimal listed,BigDecimal charged,BigDecimal rate,BigDecimal gatewayFee) {
        if (listed==null || charged==null || listed.signum()<0 || charged.signum()<0 || charged.compareTo(listed)>0 ||
                rate!=null && (rate.signum()<0 || rate.compareTo(BigDecimal.ONE)>0) ||
                gatewayFee!=null && (gatewayFee.signum()<0 || gatewayFee.compareTo(charged)>0)) {
            throw new IllegalArgumentException("Importes financieros inválidos.");
        }
        BigDecimal commission=rate==null?null:charged.multiply(rate).setScale(2,RoundingMode.HALF_UP);
        BigDecimal net=commission==null || gatewayFee==null?null:charged.subtract(commission).subtract(gatewayFee);
        return new Breakdown(listed,charged,listed.subtract(charged),rate,commission,gatewayFee,net);
    }
    @Transactional
    public void record(UUID payment) {
        var source=jdbc.queryForList("""
            SELECT p.amount_pen,p.payment_method,p.external_reference,p.payment_timestamp_utc,v.price_pen,
                COALESCE(a.organization_id,b.organization_id,CAST(? AS uuid)) AS organization_id,
                COALESCE(c.branch_id,a.primary_branch_id) AS branch_id
            FROM payment_records p JOIN membership_periods mp ON mp.id=p.period_id
            JOIN plan_versions v ON v.id=mp.plan_version_id JOIN memberships m ON m.id=p.membership_id
            JOIN clients c ON c.id=m.client_id LEFT JOIN accounts a ON a.id=c.account_id
            LEFT JOIN branches b ON b.id=c.branch_id WHERE p.id=?
            """,TenantScopeResolver.DEFAULT_ORG_ID,payment).stream().findFirst()
                .orElseThrow(()->new ResourceNotFoundException("Pago no encontrado."));
        UUID org=(UUID)source.get("organization_id");
        var terms=jdbc.queryForList("""
            SELECT id,percentage_rate FROM commercial_changes WHERE organization_id=? AND status IN ('ACCEPTED','APPLIED')
            AND effective_at<=(?::timestamp AT TIME ZONE 'UTC') AND accepted_at<=(?::timestamp AT TIME ZONE 'UTC') ORDER BY version DESC LIMIT 1
            """,org,source.get("payment_timestamp_utc"),source.get("payment_timestamp_utc"));
        UUID termId=terms.isEmpty()?null:(UUID)terms.getFirst().get("id");
        BigDecimal rate=terms.isEmpty()?null:(BigDecimal)terms.getFirst().get("percentage_rate");
        BigDecimal gateway="CULQI".equals(source.get("payment_method"))?null:BigDecimal.ZERO;
        var result=calculate((BigDecimal)source.get("price_pen"),(BigDecimal)source.get("amount_pen"),rate,gateway);
        jdbc.update("""
            INSERT INTO membership_financials(payment_id,organization_id,branch_id,listed_amount_pen,paid_amount_pen,
                discount_amount_pen,commercial_change_id,percentage_rate,platform_commission_pen,gateway_fee_pen,gym_net_amount_pen,
                status,payment_method)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(payment_id) DO NOTHING
            """,payment,org,source.get("branch_id"),result.listed(),result.charged(),result.discount(),termId,rate,
                result.commission(),gateway,result.net(),rate==null?"PENDING_TERMS":gateway==null?"PENDING_FEE":"READY",source.get("payment_method"));
        writeCommission(payment);
    }

    private void writeCommission(UUID payment) {
        jdbc.update("""
            INSERT INTO commission_ledger(id,organization_id,operation_type,source_operation_id,source_reference,payment_status,
                gross_amount_pen,gateway_fee_pen,platform_commission_pen,gym_net_amount_pen,ledger_status,settled_period,notes)
            SELECT ?,organization_id,'MEMBERSHIP',payment_id,payment_id::text,'PAID',paid_amount_pen,gateway_fee_pen,
                platform_commission_pen,gym_net_amount_pen,'CALCULADA',?,'Snapshot de condiciones aceptadas y cobro verificado'
            FROM membership_financials WHERE payment_id=? AND status='READY'
            ON CONFLICT(operation_type,source_operation_id) DO NOTHING
            """,UUID.randomUUID(),YearMonth.now(java.time.ZoneId.of("America/Lima")).toString(),payment);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> list(String email,UUID organizationId,UUID branchId) {
        var selected=scope.operationalScopeForActor(scope.resolveActorByEmail(email),organizationId,branchId);
        return jdbc.queryForList("""
            SELECT payment_id AS "paymentId",organization_id AS "organizationId",branch_id AS "branchId",
                listed_amount_pen AS "listedAmountPen",paid_amount_pen AS "paidAmountPen",discount_amount_pen AS "discountAmountPen",
                refunded_amount_pen AS "refundedAmountPen",percentage_rate AS "percentageRate",
                platform_commission_pen AS "platformCommissionPen",gateway_fee_pen AS "gatewayFeePen",
                gym_net_amount_pen AS "gymNetAmountPen",
                (SELECT COALESCE(SUM(r.commission_reversal_pen),0) FROM membership_financial_refunds r WHERE r.payment_id=membership_financials.payment_id) AS "commissionReversedPen",
                gym_net_amount_pen-refunded_amount_pen+(SELECT COALESCE(SUM(r.commission_reversal_pen),0) FROM membership_financial_refunds r WHERE r.payment_id=membership_financials.payment_id) AS "netAfterRefundPen",status,payment_method AS "paymentMethod",
                commercial_change_id AS "commercialChangeId",created_at AS "createdAt"
            FROM membership_financials WHERE organization_id=? AND (?::uuid IS NULL OR branch_id=?)
            ORDER BY created_at DESC,payment_id DESC LIMIT 150
            """,selected.organizationId(),selected.branchId(),selected.branchId());
    }
    private Map<String,Object> authorize(String email,UUID payment) {
        var row=jdbc.queryForList("SELECT * FROM membership_financials WHERE payment_id=? FOR UPDATE",payment)
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Pago no encontrado."));
        var actor=scope.resolveActorByEmail(email);
        scope.effectiveOrganizationId(actor,(UUID)row.get("organization_id"));
        if (!scope.isCompanyWideRole(actor)) scope.effectiveBranchId(actor,(UUID)row.get("branch_id"));
        return row;
    }
    @Transactional
    public void reconcileFee(String email,UUID payment,BigDecimal fee,String reference) {
        if (fee==null || fee.signum()<0 || fee.scale()>2)
            throw new IllegalArgumentException("Indica un coste de pasarela no negativo con un máximo de dos decimales.");
        var row=authorize(email,payment);
        if (reference==null || reference.trim().length()<8 || reference.trim().length()>150) throw new IllegalArgumentException("Registra referencia de conciliación.");
        BigDecimal previous=(BigDecimal)row.get("gateway_fee_pen");
        if (previous!=null) {
            if (previous.compareTo(fee)==0) return;
            throw new ConflictException("El coste conciliado ya está fijado.");
        }
        var result=calculate((BigDecimal)row.get("listed_amount_pen"),(BigDecimal)row.get("paid_amount_pen"),
                (BigDecimal)row.get("percentage_rate"),fee);
        jdbc.update("""
            UPDATE membership_financials SET gateway_fee_pen=?,gym_net_amount_pen=?,fee_reference=?,status=?
            WHERE payment_id=?
            """,fee,result.net(),reference.trim(),result.rate()==null?"PENDING_TERMS":"READY",payment);
        writeCommission(payment);
        audit.recordEvent(email,"RECONCILE_MEMBERSHIP_FEE","Payment",payment.toString(),"Referencia="+reference.trim());
    }
    private com.fasterxml.jackson.databind.JsonNode verifiedCharge(UUID payment,Map<String,Object> row) {
        if (!culqi.configured()) throw new ConflictException("Configura Culqi para verificar la devolución.");
        String reference=jdbc.queryForObject("SELECT external_reference FROM payment_records WHERE id=?",String.class,payment);
        if (reference==null || !reference.startsWith("chr_")) throw new ConflictException("El pago no tiene cargo Culqi asociado.");
        var charge=culqi.charge(reference);
        validateVerifiedCharge(reference,(BigDecimal)row.get("paid_amount_pen"),charge);
        return charge;
    }
    public static void validateVerifiedCharge(String reference,BigDecimal amount,com.fasterxml.jackson.databind.JsonNode charge) {
        if (charge==null || reference==null || !reference.equals(charge.path("id").asText()) ||
                !"PEN".equals(charge.path("currency_code").asText(charge.path("currency").asText())) ||
                !charge.path("amount").isIntegralNumber() || charge.path("amount").asLong(-1)!=amount.movePointRight(2).longValueExact()) {
            throw new ConflictException("El cargo no coincide con el pago registrado.");
        }
    }
    @Transactional
    public void captureVerifiedCharge(UUID payment,com.fasterxml.jackson.databind.JsonNode charge) {
        record(payment);
        var row=jdbc.queryForList("SELECT * FROM membership_financials WHERE payment_id=? FOR UPDATE",payment)
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Pago no encontrado."));
        String reference=jdbc.queryForObject("SELECT external_reference FROM payment_records WHERE id=?",String.class,payment);
        validateVerifiedCharge(reference,(BigDecimal)row.get("paid_amount_pen"),charge);
        if (row.get("gateway_fee_pen")!=null || !charge.path("fee_details").isArray() || charge.path("fee_details").isEmpty()) return;
        long cents=0;
        for (var fee:charge.path("fee_details")) {
            if (!"PEN".equals(fee.path("currency_code").asText()) || (!fee.path("total_amount").isIntegralNumber() || !fee.path("total_amount").canConvertToLong()) ||
                    fee.path("total_amount").asLong()<0) return;
            cents=Math.addExact(cents,fee.path("total_amount").asLong());
        }
        if (!charge.path("net_amount").isIntegralNumber() || !charge.path("net_amount").canConvertToLong() || charge.path("net_amount").asLong()<0 || cents>charge.path("amount").asLong() ||
                charge.path("amount").asLong()-charge.path("net_amount").asLong()!=cents) return;
        BigDecimal total=BigDecimal.valueOf(cents,2);
        var result=calculate((BigDecimal)row.get("listed_amount_pen"),(BigDecimal)row.get("paid_amount_pen"),
                (BigDecimal)row.get("percentage_rate"),total);
        jdbc.update("UPDATE membership_financials SET gateway_fee_pen=?,gym_net_amount_pen=?,fee_reference=?,status=? WHERE payment_id=?",
                total,result.net(),reference,result.rate()==null?"PENDING_TERMS":"READY",payment);
        writeCommission(payment);
    }

    public static BigDecimal proportionalReversal(BigDecimal original,BigDecimal refunded,BigDecimal charged) {
        return original.multiply(refunded).divide(charged,2,RoundingMode.HALF_UP);
    }
    @Transactional
    public Map<String,Object> refundCash(String email,UUID payment,UUID requestId,BigDecimal amount,String reason,String reference) {
        var row=authorize(email,payment);
        if (requestId==null || amount==null || amount.signum()<=0 || amount.scale()>2 ||
                reason==null || reason.trim().length()<8 || reference==null || reference.trim().length()<8) {
            throw new IllegalArgumentException("Indica importe, motivo y constancia de devolución.");
        }
        var old=jdbc.queryForList("""
            SELECT * FROM membership_financial_refunds
            WHERE request_id=? OR (payment_id=? AND refund_reference=?) ORDER BY created_at,id
            """,requestId,payment,reference.trim());
        if (old.size()>1) throw new ConflictException("La constancia y el identificador pertenecen a devoluciones diferentes.");
        if (!old.isEmpty()) {
            var saved=old.getFirst();
            if (!payment.equals(saved.get("payment_id")) || ((BigDecimal)saved.get("amount_pen")).compareTo(amount)!=0 ||
                    !reason.trim().equals(saved.get("reason")) || !reference.trim().equals(saved.get("refund_reference"))) {
                throw new ConflictException("La constancia o el identificador de devolución ya se usó con otros datos.");
            }
            return saved;
        }
        if (!"EFECTIVO".equals(row.get("payment_method")) && !"CULQI".equals(row.get("payment_method")))
            throw new ConflictException("La devolución requiere conciliación del medio de pago.");
        if ("CULQI".equals(row.get("payment_method"))) {
            var charge=verifiedCharge(payment,row);
            if (!charge.path("amount_refunded").isIntegralNumber()) throw new ConflictException("Culqi todavía no confirma el importe de devolución.");
            BigDecimal confirmed=BigDecimal.valueOf(charge.path("amount_refunded").asLong(-1),2);
            BigDecimal cumulative=((BigDecimal)row.get("refunded_amount_pen")).add(amount);
            if (confirmed.compareTo(cumulative)<0) throw new ConflictException("Culqi todavía no confirma esa devolución.");
        }
        BigDecimal charged=(BigDecimal)row.get("paid_amount_pen");
        BigDecimal refunded=(BigDecimal)row.get("refunded_amount_pen");
        BigDecimal total=refunded.add(amount);
        if (total.compareTo(charged)>0) throw new ConflictException("La devolución supera el saldo cobrado.");
        BigDecimal originalFee=(BigDecimal)row.get("platform_commission_pen");
        BigDecimal reversal=originalFee==null?BigDecimal.ZERO:
                proportionalReversal(originalFee,total,charged).subtract(proportionalReversal(originalFee,refunded,charged));
        UUID id=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO membership_financial_refunds(id,payment_id,request_id,amount_pen,commission_reversal_pen,
                reason,refund_reference,recorded_by) VALUES (?,?,?,?,?,?,?,?)
            """,id,payment,requestId,amount,reversal,reason.trim(),reference.trim(),email);
        jdbc.update("UPDATE membership_financials SET refunded_amount_pen=? WHERE payment_id=?",total,payment);
        if (originalFee!=null) {
            jdbc.update("""
                INSERT INTO commission_ledger(id,organization_id,operation_type,source_operation_id,source_reference,payment_status,
                    gross_amount_pen,gateway_fee_pen,platform_commission_pen,gym_net_amount_pen,ledger_status,settled_period,notes)
                VALUES (?,?,'MEMBERSHIP_REFUND',?,?,'REFUNDED',?,0,?,?,'REEMBOLSADA',?,?)
                ON CONFLICT(operation_type,source_operation_id) DO NOTHING
                """,UUID.randomUUID(),row.get("organization_id"),id,payment.toString(),amount,reversal,amount.subtract(reversal),
                YearMonth.now(java.time.ZoneId.of("America/Lima")).toString(),"Contrapartida del pago "+payment);
        }
        audit.recordEvent(email,"REFUND_MEMBERSHIP_VERIFIED","Payment",payment.toString(),"Contrapartida="+id);
        return jdbc.queryForMap("SELECT * FROM membership_financial_refunds WHERE id=?",id);
    }
}
