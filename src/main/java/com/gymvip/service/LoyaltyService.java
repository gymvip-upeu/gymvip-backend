package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional
public class LoyaltyService {
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","AUDITOR_EMPRESA");
    private static final Set<String> WRITE=Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO");
    private final JdbcTemplate jdbc;private final TenantScopeResolver tenants;private final MemberWorkspaceService members;private final AuditService audit;private final Clock clock;private final CrmCampaignService campaigns;
    public LoyaltyService(JdbcTemplate jdbc,TenantScopeResolver tenants,MemberWorkspaceService members,AuditService audit,Clock clock,CrmCampaignService campaigns){this.jdbc=jdbc;this.tenants=tenants;this.members=members;this.audit=audit;this.clock=clock;this.campaigns=campaigns;}
    private record Access(Account actor,UUID client,UUID organization,UUID branch,boolean own,boolean canManage) {}
    public record Entry(String code,int delta,String reason,String recordedAt) {}
    public record Summary(UUID accountId,UUID clientId,UUID organizationId,UUID branchId,String memberName,String memberCode,String branchName,String generatedAt,boolean enrolled,int pointsBalance,int lifetimePoints,String tierLevel,int revision,boolean canManage,List<Entry> history,boolean hasMore,String policyVersion,LoyaltyProgress.Progress progress,CrmCampaignService.Feed campaigns) {}
    public record Result(UUID requestId,UUID clientId,int revision) {}
    public record Candidate(UUID id,String name,String code) {}
    public record Command(UUID requestId,int expectedRevision,String action,Boolean enrolled,Integer pointsDelta,String reason,String reference,boolean confirmed,String policyVersion,UUID expectedClientId,UUID expectedOrganizationId,UUID expectedBranchId) {}

    private Access own(Authentication auth){
        var actor=tenants.resolveActor(auth);
        if(actor.getRoles()==null || actor.getRoles().isEmpty() || actor.getRoles().stream().anyMatch(role->!"CLIENTE".equals(role)) || members.mustChange(auth.getName()))throw new AccessDeniedException("Activa tu acceso de socio antes de consultar fidelización.");
        UUID client=members.ownClient(auth.getName());UUID branch=members.registeredBranch(client);var scope=tenants.memberScope(actor,branch);
        return new Access(actor,client,scope.organizationId(),scope.branchId(),true,true);
    }
    private Access staff(Authentication auth,UUID org,UUID branch,UUID client){
        var actor=tenants.resolveActor(auth);var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,READ) || roles.contains("SOPORTE_PLATAFORMA") || !OrderFinanceScope.has(auth,"members.read"))throw new AccessDeniedException("No tienes permiso para consultar fidelización.");
        if(branch==null || roles.contains("SUPER_ADMIN") && org==null)throw new IllegalArgumentException("Selecciona empresa y sede para consultar fidelización.");
        var scope=tenants.operationalScopeForActor(actor,org,branch);
        boolean can=!roles.contains("SUPER_ADMIN") && !Collections.disjoint(roles,WRITE) && OrderFinanceScope.has(auth,"members.update") && (!roles.contains("GERENTE_SEDE") || branch.equals(actor.getPrimaryBranchId()));
        Access access=new Access(actor,client,scope.organizationId(),scope.branchId(),false,can);checkClient(access,false);return access;
    }
    private void checkClient(Access access,boolean lock){
        var rows=jdbc.queryForList("SELECT c.id FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=? AND c.branch_id=? AND b.organization_id=? AND c.status='ACTIVO'"+(lock?" FOR UPDATE OF c":""),access.client(),access.branch(),access.organization());
        if(rows.isEmpty())throw new AccessDeniedException("El miembro ya no está activo en esta sede.");
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ) public Summary ownSummary(Authentication auth){return summary(own(auth),campaigns.ownFeed(auth));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ) public Summary staffSummary(Authentication auth,UUID org,UUID branch,UUID client){return summary(staff(auth,org,branch,client),null);}
    @Transactional(readOnly=true) public List<Candidate> candidates(Authentication auth,UUID org,UUID branch,String query){
        query=text(query,2,80);var actor=tenants.resolveActor(auth);var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,READ) || roles.contains("SOPORTE_PLATAFORMA") || !OrderFinanceScope.has(auth,"members.read"))throw new AccessDeniedException("No tienes acceso a este directorio.");
        if(branch==null || roles.contains("SUPER_ADMIN") && org==null)throw new IllegalArgumentException("Selecciona empresa y sede.");
        var scope=tenants.operationalScopeForActor(actor,org,branch);String match="%"+query.toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%";
        return jdbc.query("SELECT c.id,c.first_name||' '||c.last_name,c.member_code FROM clients c JOIN branches b ON b.id=c.branch_id WHERE b.organization_id=? AND c.branch_id=? AND c.status='ACTIVO' AND (lower(c.first_name||' '||c.last_name) LIKE ? ESCAPE '!' OR lower(COALESCE(c.member_code,'')) LIKE ? ESCAPE '!') ORDER BY c.last_name,c.first_name,c.id LIMIT 20",(r,n)->new Candidate(r.getObject(1,UUID.class),r.getString(2),r.getString(3)),scope.organizationId(),scope.branchId(),match,match);
    }
    private Map<String,Object> balance(UUID client,boolean lock){
        var rows=jdbc.queryForList("SELECT * FROM loyalty_balances WHERE client_id=?"+(lock?" FOR UPDATE":""),client);
        if(rows.isEmpty())return Map.of("enrolled",false,"points_balance",0,"lifetime_points",0,"tier_level","BRONCE","revision",0);
        var row=rows.getFirst();long points=((Number)row.get("points_balance")).longValue(),life=((Number)row.get("lifetime_points")).longValue();
        if(points<0 || life<points || life>Integer.MAX_VALUE || !Set.of("BRONCE","ORO","BLACK_VIP").contains(row.get("tier_level")))throw new ConflictException("El saldo histórico requiere revisión del gimnasio; no se reconstruyeron puntos.");
        return row;
    }
    private Summary summary(Access access,CrmCampaignService.Feed feed){
        checkClient(access,false);
        var row=balance(access.client(),false);
        var history=jdbc.query("SELECT id,points_delta,reason,created_at_utc FROM loyalty_transactions WHERE client_id=? ORDER BY created_at_utc DESC,id DESC LIMIT 31",(r,n)->new Entry("PTO-"+r.getObject(1,UUID.class).toString().substring(0,8).toUpperCase(Locale.ROOT),r.getInt(2),access.own()?"Ajuste registrado por el gimnasio":r.getString(3),r.getTimestamp(4).toLocalDateTime().atOffset(ZoneOffset.UTC).toString()),access.client());
        var identity=jdbc.queryForMap("SELECT b.name AS branch_name,c.first_name||' '||c.last_name AS member_name,c.member_code FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=? AND b.id=? AND b.organization_id=?",access.client(),access.branch(),access.organization());
        return new Summary(access.own()?access.actor().getId():null,access.client(),access.organization(),access.branch(),(String)identity.get("member_name"),(String)identity.get("member_code"),(String)identity.get("branch_name"),clock.instant().toString(),(Boolean)row.get("enrolled"),((Number)row.get("points_balance")).intValue(),((Number)row.get("lifetime_points")).intValue(),(String)row.get("tier_level"),((Number)row.get("revision")).intValue(),access.canManage(),history.stream().limit(30).toList(),history.size()>30,"LOYALTY_V1",LoyaltyProgress.calculate(((Number)row.get("lifetime_points")).intValue(),(String)row.get("tier_level")),feed);
    }
    public Result ownCommand(Authentication auth,Command input){return command(auth,own(auth),input);}
    public Result staffCommand(Authentication auth,UUID org,UUID branch,UUID client,Command input){return command(auth,staff(auth,org,branch,client),input);}
    private Result command(Authentication auth,Access access,Command input){
        if(!access.canManage())throw new AccessDeniedException("Tu cuenta solo permite consultar este programa.");
        if(access.own() && (input.expectedClientId()==null || input.expectedOrganizationId()==null || input.expectedBranchId()==null))throw new IllegalArgumentException("Actualiza la consulta antes de confirmar tu inscripción.");
        if(input.expectedClientId()!=null && !input.expectedClientId().equals(access.client()) || input.expectedOrganizationId()!=null && !input.expectedOrganizationId().equals(access.organization()) || input.expectedBranchId()!=null && !input.expectedBranchId().equals(access.branch()))throw new ConflictException("La afiliación o sede cambió. Consulta el programa actual antes de confirmar.");
        if(input.requestId()==null || input.expectedRevision()<0 || input.expectedRevision()>2147483646 || !Set.of("ENROLL","POINTS").contains(Objects.toString(input.action(),"")) || access.own() && !input.action().equals("ENROLL") || !input.confirmed() || !"LOYALTY_V1".equals(input.policyVersion()))throw new IllegalArgumentException("Confirma las condiciones y la operación de fidelización.");
        String reason=text(input.reason(),8,200),reference=text(input.reference(),0,100);
        if(input.action().equals("ENROLL") && (input.enrolled()==null || input.pointsDelta()!=null || !access.own() && input.enrolled() && reference.length()<8)
            || input.action().equals("POINTS") && (input.pointsDelta()==null || input.pointsDelta()==0 || input.pointsDelta()<-10000 || input.pointsDelta()>10000 || input.enrolled()!=null))throw new IllegalArgumentException("Revisa inscripción, referencia o variación entera de puntos (hasta10000 por ajuste).");
        String fingerprint=hash(access.organization(),access.branch(),access.client(),access.own(),input.expectedRevision(),input.action(),input.enrolled(),input.pointsDelta(),reason,reference,input.policyVersion(),input.expectedClientId(),input.expectedOrganizationId(),input.expectedBranchId());
        jdbc.update("INSERT INTO loyalty_commands(actor_account_id,request_id,client_id,payload_hash) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",access.actor().getId(),input.requestId(),access.client(),fingerprint);
        var command=jdbc.queryForList("SELECT * FROM loyalty_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",access.actor().getId(),input.requestId()).getFirst();
        if(!access.client().equals(command.get("client_id")) || !fingerprint.equals(command.get("payload_hash")))throw new ConflictException("Conserva la identidad y contenido del intento original.");
        checkClient(access,true);
        if(command.get("result_revision")!=null)return new Result(input.requestId(),access.client(),((Number)command.get("result_revision")).intValue());
        jdbc.update("INSERT INTO loyalty_balances(client_id) VALUES (?) ON CONFLICT DO NOTHING",access.client());
        var row=balance(access.client(),true);int revision=((Number)row.get("revision")).intValue();
        if(revision!=input.expectedRevision())throw new ConflictException("La inscripción o saldo cambió. Actualiza antes de confirmar.");
        UUID transaction=null;
        if(input.action().equals("ENROLL")){
            if(input.enrolled().equals(row.get("enrolled")))throw new ConflictException("La inscripción ya tiene ese estado. Consulta el resultado actual.");
            jdbc.update("UPDATE loyalty_balances SET enrolled=?,revision=revision+1,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE client_id=?",input.enrolled(),access.client());
            jdbc.update("INSERT INTO loyalty_enrollment_events(id,client_id,organization_id,branch_id,actor_account_id,enrolled,source,policy_version,evidence_hash,reason,revision) VALUES (?,?,?,?,?,?,?,'LOYALTY_V1',?,?,?)",UUID.randomUUID(),access.client(),access.organization(),access.branch(),access.actor().getId(),input.enrolled(),access.own()?"SELF":"STAFF_DECLARED",reference.isEmpty()?null:OrderPaymentLedger.hash(reference),reason,revision+1);
        }else{
            if(!Boolean.TRUE.equals(row.get("enrolled")))throw new ConflictException("El miembro no está inscrito voluntariamente en el programa.");
            long points=((Number)row.get("points_balance")).longValue()+input.pointsDelta(),life=((Number)row.get("lifetime_points")).longValue()+Math.max(0,input.pointsDelta());
            if(points<0 || points>Integer.MAX_VALUE || life>Integer.MAX_VALUE)throw new ConflictException("El ajuste supera el saldo o rango permitido. No se modificaron puntos.");
            String tier=life>=2000?"BLACK_VIP":life>=500?"ORO":"BRONCE";transaction=UUID.randomUUID();
            jdbc.update("UPDATE loyalty_balances SET points_balance=?,lifetime_points=?,tier_level=?,revision=revision+1,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE client_id=?",(int)points,(int)life,tier,access.client());
            jdbc.update("INSERT INTO loyalty_transactions(id,client_id,points_delta,reason,actor_email,created_at_utc) VALUES (?,?,?,?,?,(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'))",transaction,access.client(),input.pointsDelta(),reason,auth.getName());
        }
        jdbc.update("UPDATE loyalty_commands SET result_revision=?,transaction_id=? WHERE actor_account_id=? AND request_id=?",revision+1,transaction,access.actor().getId(),input.requestId());
        audit.recordEvent(auth.getName(),"LOYALTY_"+input.action(),"Client",access.client().toString(),"Revisión="+(revision+1)+"; origen="+(access.own()?"SELF":"STAFF"));
        return new Result(input.requestId(),access.client(),revision+1);
    }
    private static String text(String value,int min,int max){String result=value==null?"":value.trim();if(result.length()<min || result.length()>max || result.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Revisa motivo o referencia del programa.");return result;}
    private static String hash(Object... values){StringBuilder joined=new StringBuilder();for(Object value:values){String text=String.valueOf(value);joined.append(text.length()).append(':').append(text);}return OrderPaymentLedger.hash(joined.toString());}
}
