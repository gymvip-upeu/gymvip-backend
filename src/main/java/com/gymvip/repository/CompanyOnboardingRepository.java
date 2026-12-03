package com.gymvip.repository;

import com.gymvip.dto.CompanyOnboarding.Direct;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.integration.ApiPeruDevRucClient.Lookup;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.util.*;

@Repository
public class CompanyOnboardingRepository {
    private final JdbcTemplate jdbc;

    public CompanyOnboardingRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Command(String hash, UUID requestId) {}

    public Optional<Command> previous(UUID actor, String type, UUID key) {
        return jdbc.query("SELECT payload_hash,request_id FROM company_onboarding_commands WHERE actor_id=? AND command_type=? AND command_id=?",
                (rs, n) -> new Command(rs.getString(1), rs.getObject(2, UUID.class)), actor, type, key).stream().findFirst();
    }

    public void lock(UUID actor, String type, UUID key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", rs -> {}, "onboard:" + actor + ":" + type + ":" + key);
    }

    public void reserve(UUID actor, String type, UUID key, String hash) {
        jdbc.update("""
                INSERT INTO company_onboarding_commands(actor_id,command_type,command_id,payload_hash)
                VALUES (?,?,?,?) ON CONFLICT(actor_id,command_type,command_id) DO NOTHING
                """, actor,type,key,hash);
    }

    public void saveCommand(UUID actor, String type, UUID key, String hash, UUID request) {
        int rows = jdbc.update("""
                UPDATE company_onboarding_commands SET request_id=?
                WHERE actor_id=? AND command_type=? AND command_id=? AND payload_hash=? AND request_id IS NULL
                """, request,actor,type,key,hash);
        if (rows != 1) throw new IllegalStateException("No se pudo confirmar el comando empresarial.");
    }

    public record RequestState(String ruc, UUID organizationId, String status, boolean consent) {}
    public RequestState request(UUID id, boolean lock) {
        return jdbc.query("SELECT ruc, approved_organization_id, status, legal_accepted FROM organization_requests WHERE id=?" +
                (lock ? " FOR UPDATE" : ""), (rs, n) -> new RequestState(rs.getString(1), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getBoolean(4)), id).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Solicitud empresarial no encontrada."));
    }

    public Optional<Lookup> recentProof(UUID id, String ruc) {
        return jdbc.query("""
                SELECT f.* FROM company_fiscal_checks f WHERE f.request_id=? AND f.ruc=?
                  AND f.checked_at BETWEEN CURRENT_TIMESTAMP - INTERVAL '24 hours' AND CURRENT_TIMESTAMP
                  AND (f.source='APIPERUDEV' OR (f.source='SUNAT_MANUAL' AND EXISTS
                    (SELECT 1 FROM audit_events a WHERE a.action='RECORD_MANUAL_COMPANY_RUC'
                     AND a.entity_name='CompanyFiscalCheck' AND a.entity_id=f.id::text)))
                ORDER BY f.checked_at DESC, f.id DESC LIMIT 1
                """, (rs,n) -> new Lookup("FOUND".equals(rs.getString("result_code")), rs.getString("result_code"), false,
                    "Consulta fiscal registrada.", rs.getString("ruc"), rs.getString("business_name"),
                    rs.getString("fiscal_status"), rs.getString("fiscal_condition"), rs.getString("address"),
                    rs.getTimestamp("checked_at").toInstant(), true, 0, rs.getString("source")), id, ruc)
                .stream().findFirst().filter(Lookup::success);
    }

    public UUID insertDirect(Direct input, Lookup fiscal, UUID actor) {
        UUID id = UUID.randomUUID();
        String tracking = "ADM-" + UUID.randomUUID().toString().replace("-", "").substring(0,28);
        String plan = Objects.toString(input.requestedPlanCode(), "").trim().toUpperCase(Locale.ROOT);
        jdbc.update("""
                INSERT INTO organization_requests(id,tracking_code,origin,created_by,business_name,commercial_name,ruc,
                    city,district,address,contact_name,contact_email,contact_phone,branches_count,estimated_members,
                    requested_plan_code,status,legal_accepted,legal_version)
                VALUES (?,?,'ADMIN_DIRECT',?,?,?,?,?,?,?,?,?,?,?,?,?,'EN_REVISION',false,NULL)
                """, id, tracking, actor, fiscal.businessName(), input.commercialName(), input.ruc(), input.city().trim(),
                input.district().trim(), fiscal.address(), input.contactName().trim(), input.contactEmail().trim().toLowerCase(Locale.ROOT),
                input.contactPhone().trim(), Objects.requireNonNullElse(input.branchesCount(),1),
                Objects.requireNonNullElse(input.estimatedMembers(),100), plan.isBlank() ? "PRO" : plan);
        return id;
    }

    public void authorize(UUID id, UUID actor, String email, Lookup fiscal, boolean insertProof) {
        if (insertProof) jdbc.update("""
                INSERT INTO company_fiscal_checks(id,request_id,ruc,result_code,source,business_name,fiscal_status,
                    fiscal_condition,address,checked_at,checked_by) VALUES (?,?,?,'FOUND',?,?,?,?,?,?,?)
                """, UUID.randomUUID(), id, fiscal.ruc(), fiscal.source(), fiscal.businessName(), fiscal.fiscalStatus(),
                fiscal.fiscalCondition(), fiscal.address(), Timestamp.from(fiscal.checkedAt()), actor);
        jdbc.update("""
                UPDATE organization_requests SET verified_business_name=?,fiscal_status=?,fiscal_condition=?,
                  fiscal_reviewed_at=?,fiscal_reviewed_by=?,contact_authorized_by=?,contact_authorized_at=NOW()
                WHERE id=?
                """, fiscal.businessName(), fiscal.fiscalStatus(), fiscal.fiscalCondition(), Timestamp.from(fiscal.checkedAt()),
                email, actor, id);
    }

    public record CaseIdentity(String ruc,String email,UUID organization,boolean ready) {
        @Override public String toString() { return "CaseIdentity[company onboarding]"; }
    }

    public Optional<CaseIdentity> approvedIdentity(UUID request) {
        return jdbc.query("""
                SELECT r.ruc,r.contact_email,o.id,(o.status='ACTIVO' AND r.legal_accepted AND r.status='ACTIVADA')
                FROM organization_requests r JOIN organizations o ON o.id=r.approved_organization_id AND o.tax_id=r.ruc
                WHERE r.id=? AND o.status IN ('ACTIVO','PENDIENTE_ACTIVACION')
                  AND r.contact_authorized_by IS NOT NULL AND r.contact_authorized_at IS NOT NULL
                  AND r.status IN ('APROBADA','INVITACION_ENVIADA','ACTIVADA')
                FOR SHARE OF r,o
                """, (rs,n)->new CaseIdentity(rs.getString(1),rs.getString(2),rs.getObject(3,UUID.class),rs.getBoolean(4)),
                request).stream().findFirst();
    }

    public Map<String,Object> result(UUID id) {
        return jdbc.queryForMap("""
                SELECT r.id AS "requestId", r.status, o.id AS "organizationId", o.code AS "organizationCode",
                    o.name AS "organizationName", o.status AS "organizationStatus", a.status AS "contactStatus",
                    (r.contact_authorized_at IS NOT NULL) AS "contactAuthorized", r.contact_activated_at AS "contactActivatedAt",
                    COALESCE(i.email_status,'NOT_REQUIRED') AS "emailStatus"
                FROM organization_requests r JOIN organizations o ON o.id=r.approved_organization_id
                LEFT JOIN accounts a ON a.organization_id=o.id AND LOWER(a.email)=LOWER(r.contact_email)
                LEFT JOIN company_activation_invitations i ON i.request_id=r.id WHERE r.id=?
                """, id);
    }
}
