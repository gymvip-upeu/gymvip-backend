package com.gymvip.features.memberships.application;

import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.memberships.dto.MembershipQuoteRequest;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** First purchase only. Directory accounts acquire no operational access until verified payment. */
@Service
public class DirectoryMembershipService {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final MembershipPaymentLinkService links;
    private final AuditService audit;
    public DirectoryMembershipService(JdbcTemplate jdbc,TenantScopeResolver scope,MembershipPaymentLinkService links,AuditService audit) {
        this.jdbc=jdbc; this.scope=scope; this.links=links; this.audit=audit;
    }
    public record PlanChoice(UUID id,String name,BigDecimal pricePen,int durationDays,String benefits,String conditions,UUID planVersionId) {}
    public record Create(UUID requestId,UUID branchId,UUID planId,UUID planVersionId,boolean termsAccepted) {}
    public record Intent(UUID id,String status,String paymentUrl,Instant expiresAt,BigDecimal amountPen,boolean membershipActivated) {}

    private Map<String,Object> publishedBranch(UUID branch) {
        return jdbc.queryForList("""
            SELECT b.id,b.organization_id FROM branches b JOIN organizations o ON o.id=b.organization_id
            JOIN organization_commercial_profiles p ON p.organization_id=o.id
            JOIN saas_licenses l ON l.organization_id=o.id
            WHERE b.id=? AND b.status='ACTIVO' AND b.is_published AND o.status='ACTIVO' AND o.is_published
              AND p.publish_status='PUBLICADO' AND l.status IN ('ACTIVA','TRIAL')
              AND (l.expires_at IS NULL OR l.expires_at>=CURRENT_DATE)
            """,branch).stream().findFirst().orElseThrow(()->new ResourceNotFoundException("La sede no está disponible para contratar."));
    }
    @Transactional(readOnly=true)
    public List<PlanChoice> plans(UUID branch) {
        var published=publishedBranch(branch);
        return jdbc.query("""
            SELECT p.id,p.name,p.price_pen,p.duration_days,p.benefits,v.conditions,v.id AS plan_version_id FROM plans p
            JOIN LATERAL (SELECT pv.* FROM plan_versions pv WHERE pv.plan_id=p.id ORDER BY pv.version_number DESC LIMIT 1) v ON TRUE
            WHERE p.organization_id=? AND p.status='ACTIVO' AND p.price_pen=v.price_pen AND p.duration_days=v.duration_days
              AND p.name=v.name AND p.conditions IS NOT DISTINCT FROM v.conditions
            ORDER BY p.price_pen,p.name,p.id
            """,(r,n)->new PlanChoice(r.getObject(1,UUID.class),r.getString(2),r.getBigDecimal(3),r.getInt(4),r.getString(5),r.getString(6),r.getObject(7,UUID.class)),published.get("organization_id"));
    }
    @Transactional
    public Intent create(String email,Create request) {
        if(request==null || request.requestId()==null || request.branchId()==null || request.planId()==null || request.planVersionId()==null || !request.termsAccepted())
            throw new IllegalArgumentException("Selecciona una sede, un plan y acepta las condiciones de contratación.");
        var actor=scope.resolveActorByEmail(email);
        if(!actor.getRoles().equals(java.util.Set.of("CLIENTE")) || actor.isMustChangePassword() || !"ACTIVO".equals(actor.getStatus())) throw StaffAccessPolicy.denied();
        jdbc.queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",actor.getId());
        var saved=jdbc.queryForList("SELECT id,account_id,branch_id,plan_id,plan_version_id FROM directory_membership_intents WHERE request_id=?",request.requestId());
        if(!saved.isEmpty()) {
            var existing=saved.getFirst();
            if(!actor.getId().equals(existing.get("account_id")) || !request.branchId().equals(existing.get("branch_id")) || !request.planId().equals(existing.get("plan_id")) || !request.planVersionId().equals(existing.get("plan_version_id")))
                throw new ConflictException("La solicitud ya se utilizó para otra contratación.");
            return status(email,(UUID)existing.get("id"));
        }
        if(!actor.isDirectoryOnly()) throw new ConflictException("Esta contratación inicial ya fue completada. Gestiona renovaciones desde tu membresía.");
        if(!links.available()) throw new ConflictException("El pago digital aún no está habilitado. Inténtalo cuando la plataforma confirme su disponibilidad.");
        var published=publishedBranch(request.branchId());
        UUID org=(UUID)published.get("organization_id");
        jdbc.queryForList("SELECT id FROM plans WHERE id=? AND organization_id=? FOR SHARE",request.planId(),org);
        var selected=plans(request.branchId()).stream().filter(p->p.id().equals(request.planId())).findFirst().orElseThrow(StaffAccessPolicy::denied);
        if(!selected.planVersionId().equals(request.planVersionId())) throw new ConflictException("El plan cambió. Actualiza sus condiciones y confirma de nuevo antes de pagar.");
        var pending=jdbc.queryForList("SELECT id,branch_id,plan_id,plan_version_id,payment_link_id FROM directory_membership_intents WHERE account_id=? AND closed_at IS NULL FOR UPDATE",actor.getId());
        if(!pending.isEmpty()) {
            var existing=pending.getFirst();
            var previous=links.status((UUID)existing.get("payment_link_id"));
            if(!closeTerminalIntent((UUID)existing.get("id"),previous.status())) {
                if(request.branchId().equals(existing.get("branch_id")) && request.planId().equals(existing.get("plan_id")) && request.planVersionId().equals(existing.get("plan_version_id")))
                    return new Intent((UUID)existing.get("id"),previous.status(),previous.url(),previous.expiresAt(),previous.amountPen(),false);
                throw new ConflictException("Ya tienes una contratación pendiente o un pago en revisión. Consulta su estado antes de iniciar otra.");
            }
        }
        var identity=jdbc.queryForList("SELECT * FROM member_identities WHERE account_id=?",actor.getId()).stream().findFirst()
                .orElseThrow(()->new ConflictException("Completa la verificación de tus datos antes de contratar."));
        var existingClients=jdbc.queryForList("SELECT id FROM clients WHERE account_id=? FOR UPDATE",actor.getId());
        UUID client;
        if(existingClients.isEmpty()) {
            client=UUID.randomUUID();
            jdbc.update("""
                INSERT INTO clients(id,member_code,first_name,last_name,birth_date,email,email_verified,phone,phone_verified,status,account_id,branch_id)
                VALUES (?,?,?,?,?,?,TRUE,?,TRUE,'ACTIVO',?,?)
                """,client,"VIP-"+client.toString().replace("-","").substring(0,26).toUpperCase(java.util.Locale.ROOT),actor.getFirstName(),actor.getLastName(),identity.get("birth_date"),actor.getEmail(),actor.getPhone(),actor.getId(),request.branchId());
            jdbc.update("INSERT INTO documents(id,client_id,country_code,document_type,document_number,is_primary) VALUES (?,?,'PE','DNI',?,TRUE)",UUID.randomUUID(),client,identity.get("declared_dni"));
        } else {
            client=(UUID)existingClients.getFirst().get("id");
            boolean recoverable=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM directory_membership_intents WHERE account_id=? AND client_id=? AND closed_at IS NOT NULL AND activated_at IS NULL)
                  AND NOT EXISTS(SELECT 1 FROM directory_membership_intents WHERE client_id=? AND (closed_at IS NULL OR activated_at IS NOT NULL))
                  AND NOT EXISTS(SELECT 1 FROM memberships WHERE client_id=?)
                """,Boolean.class,actor.getId(),client,client,client));
            if(existingClients.size()!=1 || !recoverable)
                throw new ConflictException("La cuenta ya tiene una ficha operativa. Consulta con recepción para verificar su membresía.");
            jdbc.update("UPDATE clients SET branch_id=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",request.branchId(),client);
        }
        jdbc.update("UPDATE accounts SET organization_id=?,primary_branch_id=? WHERE id=? AND directory_only",org,request.branchId(),actor.getId());
        var link=links.create(new MembershipPaymentLinkService.CreateRequest(client,request.planId(),MembershipQuoteRequest.Operation.ENROLL),email);
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO directory_membership_intents(id,account_id,request_id,branch_id,plan_id,client_id,payment_link_id,terms_version,plan_version_id,conditions_snapshot,consented_at) VALUES (?,?,?,?,?,?,?,?,?,?,clock_timestamp())",
                id,actor.getId(),request.requestId(),request.branchId(),request.planId(),client,link.id(),identity.get("terms_version"),selected.planVersionId(),selected.conditions());
        audit.recordEvent(email,"START_DIRECTORY_MEMBERSHIP","DirectoryMembership",id.toString(),"Sede="+request.branchId());
        return new Intent(id,link.status(),link.url(),link.expiresAt(),link.amountPen(),false);
    }
    @Transactional
    public Intent status(String email,UUID id) {
        var actor=scope.resolveActorByEmail(email);
        // Polling, replacement and webhook must acquire the account before intent/link rows.
        jdbc.queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",actor.getId());
        var intent=jdbc.queryForList("SELECT payment_link_id,activated_at FROM directory_membership_intents WHERE id=? AND account_id=?",id,actor.getId())
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Contratación no encontrada."));
        var link=links.status((UUID)intent.get("payment_link_id"));
        closeTerminalIntent(id,link.status());
        return new Intent(id,link.status(),link.url(),link.expiresAt(),link.amountPen(),"PAID".equals(link.status()) && intent.get("activated_at")!=null);
    }
    @Transactional
    public Intent current(String email) {
        var actor=scope.resolveActorByEmail(email);
        if(!actor.getRoles().equals(java.util.Set.of("CLIENTE"))) throw StaffAccessPolicy.denied();
        var ids=jdbc.queryForList("SELECT id FROM directory_membership_intents WHERE account_id=? ORDER BY (closed_at IS NULL) DESC,(activated_at IS NOT NULL) DESC,consented_at DESC,id DESC LIMIT 1",UUID.class,actor.getId());
        return ids.isEmpty()?null:status(email,ids.getFirst());
    }
    private boolean closeTerminalIntent(UUID id,String status) {
        if(!java.util.Set.of("EXPIRED","CANCELLED","FAILED").contains(status)) return false;
        return jdbc.update("""
            UPDATE directory_membership_intents i SET closed_at=NOW(),closure_reason=?
            WHERE i.id=? AND i.closed_at IS NULL AND i.activated_at IS NULL
              AND EXISTS(SELECT 1 FROM membership_payment_links l WHERE l.id=i.payment_link_id
                         AND l.provider_transaction_id IS NULL AND l.sale_payment_id IS NULL
                         AND l.status IN ('EXPIRED','CANCELLED','FAILED'))
            """,status,id)>0;
    }

}
