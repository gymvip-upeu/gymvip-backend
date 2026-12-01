package com.gymvip.service;

import com.gymvip.integration.ApiPeruDevRucClient;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.service.AuditService;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class CompanyFiscalVerificationService {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final ApiPeruDevRucClient provider;
    private final AuditService audit;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public CompanyFiscalVerificationService(JdbcTemplate jdbc, TenantScopeResolver scope,
            ApiPeruDevRucClient provider, AuditService audit, Clock clock, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.provider = provider;
        this.audit = audit;
        this.clock = clock;
        this.transactions = new TransactionTemplate(manager);
    }

    private Account platformActor(String email) {
        Account actor = scope.resolveActorByEmail(email);
        if (!scope.isGlobalPlatformRole(actor)) throw StaffAccessPolicy.denied();
        return actor;
    }

    private Map<String, Object> request(UUID id, boolean lock) {
        return jdbc.queryForList("""
                SELECT id,ruc,status,approved_organization_id FROM organization_requests WHERE id=?
                """ + (lock ? " FOR UPDATE" : ""), id).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Solicitud empresarial no encontrada."));
    }

    private void requireReviewable(Map<String, Object> request) {
        if (request.get("approved_organization_id") != null
                || !List.of("RECIBIDA", "EN_REVISION", "OBSERVADA").contains(request.get("status"))) {
            throw new ConflictException("La solicitud no admite una nueva verificación previa a la aprobación.");
        }
    }

    public ApiPeruDevRucClient.Lookup verify(String email, UUID requestId) {
        Account actor = platformActor(email);
        var request = request(requestId, false);
        requireReviewable(request);
        String ruc = String.valueOf(request.get("ruc"));
        var cached = jdbc.query("""
                SELECT ruc,business_name,fiscal_status,fiscal_condition,address,checked_at
                FROM company_fiscal_checks WHERE request_id=? AND ruc=? AND result_code='FOUND' AND checked_at>=?
                ORDER BY checked_at DESC LIMIT 1
                """, (rs, row) -> new ApiPeruDevRucClient.Lookup(true, "FOUND", false,
                    "Consulta fiscal reciente. Revisa representación y contacto antes de aprobar.",
                    rs.getString("ruc"), rs.getString("business_name"), rs.getString("fiscal_status"),
                    rs.getString("fiscal_condition"), rs.getString("address"), rs.getTimestamp("checked_at").toInstant()),
                requestId, ruc, Timestamp.from(clock.instant().minus(Duration.ofHours(24))));
        if (!cached.isEmpty()) return cached.getFirst();
        // La petición externa se ejecuta fuera de la transacción que bloquea y actualiza la solicitud.
        ApiPeruDevRucClient.Lookup result = provider.lookup(ruc);
        transactions.executeWithoutResult(status -> {
            var current = request(requestId, true);
            requireReviewable(current);
            if (!ruc.equals(current.get("ruc"))) throw new ConflictException("El RUC cambió durante la consulta. Revisa la solicitud.");
            jdbc.update("""
                    INSERT INTO company_fiscal_checks(id,request_id,ruc,result_code,source,business_name,fiscal_status,
                        fiscal_condition,address,checked_at,checked_by) VALUES (?,?,?,?,'APIPERUDEV',?,?,?,?,?,?)
                    """, UUID.randomUUID(), requestId, ruc, result.code(), result.businessName(), result.fiscalStatus(),
                    result.fiscalCondition(), result.address(), Timestamp.from(result.checkedAt()), actor.getId());
            if (result.success()) {
                jdbc.update("""
                        UPDATE organization_requests SET verified_business_name=?,fiscal_status=?,fiscal_condition=?,
                            fiscal_reviewed_at=?,fiscal_reviewed_by=?,updated_at_utc=NOW() WHERE id=?
                        """, result.businessName(), result.fiscalStatus(), result.fiscalCondition(),
                        Timestamp.from(result.checkedAt()), email, requestId);
            }
            audit.recordEvent(email, "VERIFY_COMPANY_RUC", "OrganizationRequest", requestId.toString(), result.code());
        });
        return result;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> history(String email, UUID requestId) {
        platformActor(email);
        request(requestId, false);
        return jdbc.queryForList("""
                SELECT id,ruc,result_code AS "code",source,business_name AS "businessName",fiscal_status AS "fiscalStatus",
                    fiscal_condition AS "fiscalCondition",address,checked_at AS "checkedAt",checked_by AS "checkedBy"
                FROM company_fiscal_checks WHERE request_id=? ORDER BY checked_at DESC,id DESC LIMIT 100
                """, requestId);
    }
}
