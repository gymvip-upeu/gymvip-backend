package com.gymvip.features.organization.application;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class CommercialChangeService {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final AuditService audit;
    private final Clock clock;
    public CommercialChangeService(JdbcTemplate jdbc,TenantScopeResolver scope,AuditService audit,Clock clock) {
        this.jdbc=jdbc; this.scope=scope; this.audit=audit; this.clock=clock;
    }
    public record Change(UUID id,UUID organizationId,int version,String status,String motive,String termsText,
                         BigDecimal percentageRate,int maxBranches,int maxUsers,Instant effectiveAt,
                         Instant createdAt,Instant acceptedAt,String consultationText) {}
    public record Proposal(UUID organizationId,String motive,String termsText,BigDecimal percentageRate,
                           int maxBranches,int maxUsers,Instant effectiveAt) {}

    @Transactional(readOnly=true)
    public List<Change> list(String email,UUID organizationId) {
        Account actor=scope.resolveActorByEmail(email);
        if (!scope.isGlobalPlatformRole(actor) && !StaffAccessPolicy.isCompanyAdmin(actor)) throw StaffAccessPolicy.denied();
        if (scope.isGlobalPlatformRole(actor) && organizationId==null) throw new IllegalArgumentException("Selecciona una empresa.");
        return rows("WHERE organization_id=? ORDER BY version DESC",scope.effectiveOrganizationId(actor,organizationId));
    }
    @Transactional(readOnly=true)
    public List<java.util.Map<String,Object>> notices(String email) {
        Account actor=scope.resolveActorByEmail(email);
        if (!scope.isGlobalPlatformRole(actor) && !StaffAccessPolicy.isCompanyAdmin(actor)) throw StaffAccessPolicy.denied();
        return jdbc.queryForList("""
            SELECT id,change_id AS "changeId",title,message,created_at AS "createdAt"
            FROM commercial_change_notices WHERE account_id=? ORDER BY created_at DESC LIMIT 50
            """,actor.getId());
    }
    public static void validate(Proposal p,Instant now) {
        if (p.organizationId()==null || p.motive()==null || p.motive().trim().length()<8 || p.motive().length()>2000 ||
            p.termsText()==null || p.termsText().trim().length()<20 || p.termsText().length()>30000 ||
            p.percentageRate()==null || p.percentageRate().signum()<0 || p.percentageRate().compareTo(BigDecimal.ONE)>0 ||
            p.percentageRate().scale()>4 || p.maxBranches()<1 || p.maxUsers()<1 ||
            p.effectiveAt()==null || !p.effectiveAt().isAfter(now)) {
            throw new IllegalArgumentException("Completa motivo, condiciones, tasa entre 0 y 1, límites positivos y vigencia futura.");
        }
    }
    @Transactional
    public Change propose(String email,Proposal proposal) {
        Account actor=scope.resolveActorByEmail(email);
        if (!scope.isGlobalPlatformRole(actor)) throw StaffAccessPolicy.denied();
        validate(proposal,clock.instant());
        lockCompany(proposal.organizationId());
        var pending=rows("WHERE organization_id=? AND status IN ('PROPOSED','QUESTIONED','ACCEPTED')",proposal.organizationId());
        if (!pending.isEmpty()) {
            var current=pending.getFirst();
            if (current.motive().equals(proposal.motive().trim()) && current.termsText().equals(proposal.termsText().trim()) &&
                    current.percentageRate().compareTo(proposal.percentageRate())==0 &&
                    current.maxBranches()==proposal.maxBranches() && current.maxUsers()==proposal.maxUsers() &&
                    current.effectiveAt().equals(proposal.effectiveAt())) return current;
        }
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM commercial_changes WHERE organization_id=? AND status='ACCEPTED')",
                Boolean.class,proposal.organizationId()))) throw new ConflictException("Hay un reajuste aceptado pendiente de vigencia.");
        jdbc.update("UPDATE commercial_changes SET status='SUPERSEDED' WHERE organization_id=? AND status IN ('PROPOSED','QUESTIONED')",proposal.organizationId());
        int version=jdbc.queryForObject("SELECT COALESCE(MAX(version),0)+1 FROM commercial_changes WHERE organization_id=?",Integer.class,proposal.organizationId());
        UUID id=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO commercial_changes(id,organization_id,version,status,motive,terms_text,percentage_rate,max_branches,
                max_users,effective_at,created_at,proposed_by) VALUES (?,?,?,'PROPOSED',?,?,?,?,?,?,?,?)
            """,id,proposal.organizationId(),version,proposal.motive().trim(),proposal.termsText().trim(),proposal.percentageRate(),
                proposal.maxBranches(),proposal.maxUsers(),Timestamp.from(proposal.effectiveAt()),Timestamp.from(clock.instant()),actor.getId());
        notifyAdministrators(proposal.organizationId(),id,"Reajuste comercial propuesto",proposal.motive().trim()+" Revisa las condiciones y acepta o envía una consulta.");
        audit.recordEvent(email,"PROPOSE_COMMERCIAL_CHANGE","CommercialChange",id.toString(),"Versión "+version);
        return get(id,false);
    }
    @Transactional
    public Change accept(String email,UUID id,int version,boolean termsAccepted) {
        Change change=authorizedChange(email,id);
        if (!termsAccepted || version!=change.version()) throw new ConflictException("Revisa y acepta la versión vigente.");
        if (List.of("ACCEPTED","APPLIED").contains(change.status())) return change;
        if (!List.of("PROPOSED","QUESTIONED").contains(change.status()) || !change.effectiveAt().isAfter(clock.instant()))
            throw new ConflictException("La propuesta venció o fue reemplazada. Solicita una versión actualizada.");
        jdbc.update("UPDATE commercial_changes SET status='ACCEPTED',accepted_at=?,accepted_by=? WHERE id=?",
                Timestamp.from(clock.instant()),scope.resolveActorByEmail(email).getId(),id);
        notifyAdministrators(change.organizationId(),id,"Reajuste aceptado","La versión "+version+" entrará en vigor en la fecha indicada.");
        audit.recordEvent(email,"ACCEPT_COMMERCIAL_CHANGE","CommercialChange",id.toString(),"Versión "+version);
        return get(id,false);
    }
    @Transactional
    public Change question(String email,UUID id,String message) {
        Change change=authorizedChange(email,id);
        if (message==null || message.trim().length()<8 || message.length()>2000) throw new IllegalArgumentException("Describe tu consulta entre 8 y 2000 caracteres.");
        if (!List.of("PROPOSED","QUESTIONED").contains(change.status())) throw new ConflictException("La propuesta ya no admite consultas previas.");
        if ("QUESTIONED".equals(change.status()) && message.trim().equals(change.consultationText())) return change;
        jdbc.update("UPDATE commercial_changes SET status='QUESTIONED',consultation_text=? WHERE id=?",message.trim(),id);
        audit.recordEvent(email,"QUESTION_COMMERCIAL_CHANGE","CommercialChange",id.toString(),"Consulta recibida");
        jdbc.update("""
            INSERT INTO commercial_change_notices(id,change_id,account_id,title,message)
            SELECT ?,?,proposed_by,'Consulta sobre reajuste',? FROM commercial_changes WHERE id=?
            """,UUID.randomUUID(),id,message.trim(),id);
        return get(id,false);
    }
    private Change authorizedChange(String email,UUID id) {
        Account actor=scope.resolveActorByEmail(email);
        if (!StaffAccessPolicy.isCompanyAdmin(actor) || scope.isGlobalPlatformRole(actor)) throw StaffAccessPolicy.denied();
        Change change=get(id,true);
        scope.effectiveOrganizationId(actor,change.organizationId());
        return change;
    }
    private void lockCompany(UUID org) {
        if (jdbc.queryForList("SELECT id FROM organizations WHERE id=? FOR UPDATE",UUID.class,org).isEmpty())
            throw new ResourceNotFoundException("Empresa no encontrada.");
    }
    private Change get(UUID id,boolean lock) {
        return rows("WHERE id=?"+(lock?" FOR UPDATE":""),id).stream().findFirst()
                .orElseThrow(()->new ResourceNotFoundException("Reajuste no encontrado."));
    }
    private List<Change> rows(String suffix,Object... args) {
        return jdbc.query("""
            SELECT id,organization_id,version,status,motive,terms_text,percentage_rate,max_branches,max_users,
                effective_at,created_at,accepted_at,consultation_text FROM commercial_changes
            """+suffix,(r,n)->new Change(r.getObject("id",UUID.class),r.getObject("organization_id",UUID.class),
                r.getInt("version"),r.getString("status"),r.getString("motive"),r.getString("terms_text"),r.getBigDecimal("percentage_rate"),
                r.getInt("max_branches"),r.getInt("max_users"),r.getTimestamp("effective_at").toInstant(),
                r.getTimestamp("created_at").toInstant(),r.getTimestamp("accepted_at")==null?null:r.getTimestamp("accepted_at").toInstant(),
                r.getString("consultation_text")),args);
    }
    private void notifyAdministrators(UUID org,UUID change,String title,String message) {
        for (UUID account:jdbc.queryForList("""
            SELECT a.id FROM accounts a WHERE a.organization_id=? AND a.status='ACTIVO'
            AND EXISTS(SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id IN ('ADMIN_EMPRESA','ADMIN'))
            """,UUID.class,org)) {
            jdbc.update("INSERT INTO commercial_change_notices(id,change_id,account_id,title,message) VALUES (?,?,?,?,?)",
                    UUID.randomUUID(),change,account,title,message);
        }
    }
    @Scheduled(fixedDelay=60000)
    @Transactional
    public void applyAcceptedChanges() {
        var due=jdbc.queryForList("""
            SELECT id,organization_id,max_branches,max_users,version FROM commercial_changes
            WHERE status='ACCEPTED' AND effective_at<=? ORDER BY effective_at,id FOR UPDATE SKIP LOCKED
            """,Timestamp.from(clock.instant()));
        for (var row:due) {
            UUID id=(UUID)row.get("id");
            UUID org=(UUID)row.get("organization_id");
            lockCompany(org);
            jdbc.update("UPDATE saas_licenses SET max_branches=?,max_users=?,updated_at=NOW() WHERE organization_id=?",
                    row.get("max_branches"),row.get("max_users"),org);
            jdbc.update("UPDATE commercial_changes SET status='APPLIED',applied_at=? WHERE id=?",Timestamp.from(clock.instant()),id);
            notifyAdministrators(org,id,"Nuevas condiciones vigentes","La versión "+row.get("version")+" ya está vigente.");
            audit.recordEvent("system","APPLY_COMMERCIAL_CHANGE","CommercialChange",id.toString(),"Condiciones aceptadas aplicadas");
        }
    }
}
