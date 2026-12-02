package com.gymvip.service;

import com.gymvip.service.MemberWorkspaceService;
import com.gymvip.service.AuditService;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Solicitud de atención comercial: no registra cobros ni activa membresías. */
@Service
public class MembershipPlanRequestService {
    private final JdbcTemplate jdbc;
    private final MemberWorkspaceService members;
    private final TenantScopeResolver scopes;
    private final AuditService audit;
    public MembershipPlanRequestService(JdbcTemplate jdbc, MemberWorkspaceService members, TenantScopeResolver scopes, AuditService audit) {
        this.jdbc=jdbc; this.members=members; this.scopes=scopes; this.audit=audit;
    }
    private static final String SELECT = """
        SELECT r.id, r.client_id AS "clientId", c.member_code AS "memberCode",
            c.first_name AS "firstName", c.last_name AS "lastName", c.email,
            r.plan_id AS "planId", r.plan_name AS "planName", r.duration_days AS "durationDays",
            r.price_pen AS "pricePen", r.status, r.requested_at AS "requestedAt",
            r.review_note AS "reviewNote"
        FROM membership_plan_requests r JOIN clients c ON c.id=r.client_id
        """;
    @Transactional(readOnly=true)
    public Map<String,Object> current(String email) {
        return jdbc.queryForList(SELECT+" WHERE r.client_id=? AND r.status='PENDIENTE'",members.ownClient(email)).stream().findFirst().orElse(null);
    }
    @Transactional
    public Map<String,Object> submit(String email, UUID planId) {
        UUID client=members.ownClient(email);
        var owner=jdbc.queryForMap("SELECT branch_id FROM clients WHERE id=? FOR UPDATE",client);
        UUID branch=(UUID)owner.get("branch_id");
        if (branch==null) throw new IllegalArgumentException("Tu cuenta necesita una sede asignada. Contacta a recepción.");
        UUID org;
        try { org=scopes.effectiveOrganizationId(scopes.resolveActorByEmail(email),null); }
        catch (org.springframework.security.access.AccessDeniedException denied) {
            throw new ResourceNotFoundException("Tu sede no está disponible en la empresa de tu cuenta. Contacta a recepción.");
        }
        boolean active=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM branches WHERE id=? AND organization_id=? AND status='ACTIVO')",Boolean.class,branch,org));
        if(!active) throw new ResourceNotFoundException("Tu sede no está disponible en la empresa de tu cuenta. Contacta a recepción.");
        var pending=current(email);
        if(pending!=null) {
            if(planId.toString().equals(pending.get("planId").toString())) return pending;
            throw new ConflictException("Ya tienes una solicitud pendiente. Espera la atención de recepción.");
        }
        var plan=jdbc.queryForList("SELECT name,duration_days,price_pen FROM plans WHERE id=? AND organization_id=? AND status='ACTIVO'",planId,org)
            .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("El plan no está disponible en tu empresa."));
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO membership_plan_requests(id,client_id,plan_id,organization_id,branch_id,plan_name,duration_days,price_pen) VALUES (?,?,?,?,?,?,?,?)",
            id,client,planId,org,branch,plan.get("name"),plan.get("duration_days"),plan.get("price_pen"));
        audit.recordEvent(email,"REQUEST_MEMBERSHIP_PLAN","MembershipPlanRequest",id.toString(),"Solicitud enviada a recepción.");
        return current(email);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> list(String email) {
        var actor=scopes.resolveActorByEmail(email);
        var scope=scopes.operationalScopeForActor(actor,null,null);
        return jdbc.queryForList(SELECT+" WHERE r.organization_id=? AND (CAST(? AS uuid) IS NULL OR r.branch_id=?) ORDER BY r.requested_at DESC LIMIT 200",
            scope.organizationId(),scope.branchId(),scope.branchId());
    }
    @Transactional
    public void review(String email, UUID id, String status, String note) {
        if(!Set.of("ATENDIDA","RECHAZADA").contains(status) || note==null || note.isBlank() || note.length()>500)
            throw new IllegalArgumentException("Selecciona un resultado e indica un motivo de hasta 500 caracteres.");
        var scope=scopes.operationalScopeForActor(scopes.resolveActorByEmail(email),null,null);
        int changed=jdbc.update("UPDATE membership_plan_requests SET status=?,review_note=?,reviewed_by=?,reviewed_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDIENTE' AND organization_id=? AND (CAST(? AS uuid) IS NULL OR branch_id=?)",
            status,note.trim(),email,id,scope.organizationId(),scope.branchId(),scope.branchId());
        if(changed!=1) throw new ConflictException("La solicitud ya fue atendida o no está disponible en tu sede.");
        audit.recordEvent(email,"REVIEW_MEMBERSHIP_PLAN","MembershipPlanRequest",id.toString(),status+": "+note.trim());
    }
}
