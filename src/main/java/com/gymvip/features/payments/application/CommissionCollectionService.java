package com.gymvip.features.payments.application;

import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class CommissionCollectionService {
    private static final String COLUMNS = """
            id,ledger_id AS "ledgerId",organization_id AS "organizationId",request_id AS "requestId",
            amount_pen AS "amountPen",reference,paid_at AS "paidAt",notes,
            recorded_by AS "recordedBy",created_at AS "createdAt"
            """;
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final AuditService audit;
    private final Clock clock;

    public CommissionCollectionService(JdbcTemplate jdbc,TenantScopeResolver scope,AuditService audit,Clock clock) {
        this.jdbc=jdbc;
        this.scope=scope;
        this.audit=audit;
        this.clock=clock;
    }

    public record Evidence(UUID requestId,BigDecimal amountPen,String reference,Instant paidAt,String notes) {}

    public static void validate(Evidence evidence,Instant now) {
        if (evidence==null || evidence.requestId()==null || evidence.amountPen()==null
                || evidence.amountPen().signum()<0 || evidence.amountPen().scale()>2
                || evidence.reference()==null || evidence.reference().trim().length()<8
                || evidence.reference().length()>150 || evidence.paidAt()==null
                || evidence.paidAt().isAfter(now) || evidence.notes()!=null && evidence.notes().length()>2000) {
            throw new IllegalArgumentException("Completa el importe, la referencia y la fecha del cobro realizado.");
        }
    }

    @Transactional
    public Map<String,Object> record(String email,UUID ledgerId,Evidence evidence) {
        var actor=scope.resolveActorByEmail(email);
        if (!scope.isGlobalPlatformRole(actor)) throw StaffAccessPolicy.denied();
        validate(evidence,clock.instant());
        var preview=jdbc.queryForList("SELECT source_operation_id FROM commission_ledger WHERE id=?",ledgerId)
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Comisión no encontrada."));
        var financial=jdbc.queryForList("SELECT payment_id,organization_id,status,paid_amount_pen,gateway_fee_pen,gym_net_amount_pen,platform_commission_pen FROM membership_financials WHERE payment_id=? FOR UPDATE",preview.get("source_operation_id"));
        if (financial.isEmpty()) throw new ConflictException("La comisión no tiene un cobro verificable. Revisa el origen antes de conciliar.");
        var ledger=jdbc.queryForList("SELECT * FROM commission_ledger WHERE id=? FOR UPDATE",ledgerId).getFirst();
        var source=financial.getFirst();
        if (!"MEMBERSHIP".equals(ledger.get("operation_type")) || !"READY".equals(source.get("status"))
                || !source.get("organization_id").equals(ledger.get("organization_id"))
                || !sameAmount(source.get("platform_commission_pen"),ledger.get("platform_commission_pen"))
                || !sameAmount(source.get("paid_amount_pen"),ledger.get("gross_amount_pen"))
                || !sameAmount(source.get("gateway_fee_pen"),ledger.get("gateway_fee_pen"))
                || !sameAmount(source.get("gym_net_amount_pen"),ledger.get("gym_net_amount_pen"))) {
            throw new ConflictException("La comisión no coincide con el desglose del pago verificado.");
        }
        var existing=jdbc.queryForList("SELECT "+COLUMNS+" FROM commission_collection_evidence WHERE ledger_id=? OR request_id=?",
                ledgerId,evidence.requestId());
        if (!existing.isEmpty()) {
            var saved=existing.getFirst();
            Object storedDate=saved.get("paidAt");
            Instant paidAt=storedDate instanceof Timestamp timestamp ? timestamp.toInstant()
                    : ((java.time.OffsetDateTime)storedDate).toInstant();
            if (!ledgerId.equals(saved.get("ledgerId")) || !evidence.requestId().equals(saved.get("requestId"))
                    || evidence.amountPen().compareTo((BigDecimal)saved.get("amountPen"))!=0
                    || !evidence.reference().trim().equals(saved.get("reference")) || !evidence.paidAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS).equals(paidAt)
                    || !java.util.Objects.equals(normalizeNotes(evidence.notes()),saved.get("notes"))) {
                throw new ConflictException("El cobro ya está registrado con otros datos.");
            }
            return saved;
        }
        if ("MEMBERSHIP_REFUND".equals(ledger.get("operation_type"))
                || !List.of("CALCULADA","FACTURADA").contains(ledger.get("ledger_status"))) {
            throw new ConflictException("La operación no admite registrar un nuevo cobro de comisión.");
        }
        BigDecimal reversed=jdbc.queryForObject("""
                SELECT COALESCE(SUM(commission_reversal_pen),0) FROM membership_financial_refunds
                WHERE payment_id=?
                """,BigDecimal.class,ledger.get("source_operation_id"));
        BigDecimal due=((BigDecimal)ledger.get("platform_commission_pen")).subtract(reversed);
        if (evidence.amountPen().compareTo(due)!=0) {
            throw new ConflictException("El importe debe coincidir con la comisión pendiente después de devoluciones.");
        }
        UUID id=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO commission_collection_evidence(id,ledger_id,organization_id,request_id,amount_pen,
                    reference,paid_at,notes,recorded_by) VALUES (?,?,?,?,?,?,?,?,?)
                """,id,ledgerId,ledger.get("organization_id"),evidence.requestId(),evidence.amountPen(),
                evidence.reference().trim(),Timestamp.from(evidence.paidAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS)),normalizeNotes(evidence.notes()),actor.getId());
        jdbc.update("UPDATE commission_ledger SET ledger_status='COBRADA',updated_at_utc=NOW() WHERE id=?",ledgerId);
        audit.recordEvent(email,"COLLECT_PLATFORM_COMMISSION","CommissionLedger",ledgerId.toString(),"Evidencia="+id);
        return jdbc.queryForMap("SELECT "+COLUMNS+" FROM commission_collection_evidence WHERE id=?",id);
    }

    private boolean sameAmount(Object left,Object right) {
        return left instanceof BigDecimal first && right instanceof BigDecimal second && first.compareTo(second)==0;
    }

    private String normalizeNotes(String notes) {
        return notes==null || notes.isBlank()?null:notes.trim();
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> list(String email,UUID organizationId) {
        var actor=scope.resolveActorByEmail(email);
        if (!scope.isCompanyWideRole(actor)) throw StaffAccessPolicy.denied();
        if (scope.isGlobalPlatformRole(actor) && organizationId==null) {
            throw new IllegalArgumentException("Selecciona una empresa.");
        }
        UUID org=scope.effectiveOrganizationId(actor,organizationId);
        return jdbc.queryForList("SELECT "+COLUMNS+" FROM commission_collection_evidence WHERE organization_id=? ORDER BY paid_at DESC,id DESC LIMIT 150",org);
    }
}
