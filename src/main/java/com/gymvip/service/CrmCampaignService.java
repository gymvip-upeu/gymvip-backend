package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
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

/** In-app publication only. Does not enqueue email, WhatsApp or push. */
@Service
@Transactional
public class CrmCampaignService {
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","AUDITOR_EMPRESA");
    private static final Set<String> MANAGE=Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE");
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver tenants;
    private final MemberWorkspaceService members;
    private final AuditService audit;
    private final Clock clock;
    public CrmCampaignService(JdbcTemplate jdbc,TenantScopeResolver tenants,MemberWorkspaceService members,AuditService audit,Clock clock){this.jdbc=jdbc;this.tenants=tenants;this.members=members;this.audit=audit;this.clock=clock;}
    private record Access(Account actor,UUID organization,UUID branch,boolean canManage) {}
    private record Own(Account actor,UUID client,UUID organization,UUID branch) {}
    private record Recipient(UUID client,int consentRevision) {}
    public record Campaign(UUID id,String code,String title,String message,String segment,String expiresOn,String status,int revision,int recipientCount) {}
    public record Page(List<Campaign> items,int page,boolean hasNext,boolean canManage,String today) {}
    public record Audience(int eligibleCount,boolean exceedsLimit,int limit,String checkedAt) {}
    public record Event(int revision,String action,String title,String message,String segment,String expiresOn,String reason,String recordedAt) {}
    public record Detail(Campaign campaign,List<Event> history,boolean hasMore,boolean canManage) {}
    public record Command(UUID requestId,int expectedRevision,String action,String title,String message,String segment,LocalDate expiresOn,String reason,boolean confirmed) {}
    public record Result(UUID requestId,UUID campaignId,int revision) {}
    public record Preference(boolean enabled,int revision,String policyVersion) {}
    public record Message(String code,String title,String message,String expiresOn) {}
    public record Feed(Preference preference,List<Message> items,boolean hasMore) {}
    public record Consent(UUID requestId,int expectedRevision,boolean enabled,UUID expectedClientId,UUID expectedOrganizationId,UUID expectedBranchId,boolean confirmed,String policyVersion) {}
    public record ConsentResult(UUID requestId,UUID clientId,int revision) {}

    private Access access(Authentication auth,UUID org,UUID branch){
        var actor=tenants.resolveActor(auth);var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,READ)||roles.contains("SOPORTE_PLATAFORMA")||!OrderFinanceScope.has(auth,"members.read")||!OrderFinanceScope.has(auth,"communications.read"))throw new AccessDeniedException("Tu cuenta no permite consultar campañas de esta sede.");
        if(branch==null||roles.contains("SUPER_ADMIN")&&org==null)throw new IllegalArgumentException("Selecciona empresa y sede.");
        var scope=tenants.operationalScopeForActor(actor,org,branch);
        if(!branch.equals(scope.branchId())||org!=null&&!org.equals(scope.organizationId()))throw new AccessDeniedException("El ámbito de la campaña no coincide con tu cuenta.");
        boolean can=!roles.contains("SUPER_ADMIN")&&!Collections.disjoint(roles,MANAGE)&&OrderFinanceScope.has(auth,"communications.configure")&&(!roles.contains("GERENTE_SEDE")||branch.equals(actor.getPrimaryBranchId()));
        return new Access(actor,scope.organizationId(),scope.branchId(),can);
    }
    private Own own(Authentication auth){
        var actor=tenants.resolveActor(auth);
        if(actor.getRoles()==null||actor.getRoles().isEmpty()||actor.getRoles().stream().anyMatch(role->!"CLIENTE".equals(role))||members.mustChange(auth.getName()))throw new AccessDeniedException("Activa tu acceso de socio para esta preferencia.");
        UUID client=members.ownClient(auth.getName()),branch=members.registeredBranch(client);var scope=tenants.memberScope(actor,branch);
        if(jdbc.queryForList("SELECT id FROM clients WHERE id=? AND branch_id=? AND account_id=? AND status='ACTIVO'",client,branch,actor.getId()).isEmpty())throw new AccessDeniedException("Tu afiliación no está activa.");
        rejectPrivacySuppression(client);
        return new Own(actor,client,scope.organizationId(),branch);
    }
    private Campaign row(Map<String,Object> row){UUID id=(UUID)row.get("id");return new Campaign(id,"CAM-"+id.toString().substring(0,8).toUpperCase(Locale.ROOT),(String)row.get("title"),(String)row.get("message"),(String)row.get("segment"),row.get("expires_on").toString(),(String)row.get("status"),((Number)row.get("revision")).intValue(),((Number)row.get("recipient_count")).intValue());}
    private Campaign load(Access access,UUID id,boolean lock){return jdbc.queryForList("SELECT * FROM crm_campaigns WHERE id=? AND organization_id=? AND branch_id=?"+(lock?" FOR UPDATE":""),id,access.organization(),access.branch()).stream().findFirst().map(this::row).orElseThrow(()->new ResourceNotFoundException("Campaña no disponible en esta sede."));}
    @Transactional(readOnly=true) public Page list(Authentication auth,UUID org,UUID branch,int page){
        var a=access(auth,org,branch);if(page<0||page>5000)throw new IllegalArgumentException("Revisa la página.");
        var rows=jdbc.queryForList("SELECT * FROM crm_campaigns WHERE organization_id=? AND branch_id=? ORDER BY created_at_utc DESC,id DESC LIMIT 26 OFFSET ?",a.organization(),a.branch(),page*25);
        return new Page(rows.stream().limit(25).map(this::row).toList(),page,rows.size()>25,a.canManage(),today().toString());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ) public Detail detail(Authentication auth,UUID org,UUID branch,UUID id){
        var a=access(auth,org,branch);var value=load(a,id,false);
        var events=jdbc.query("SELECT * FROM crm_campaign_events WHERE campaign_id=? ORDER BY revision DESC LIMIT 101",(r,n)->new Event(r.getInt("revision"),r.getString("action"),r.getString("title"),r.getString("message"),r.getString("segment"),r.getDate("expires_on").toString(),r.getString("reason"),r.getTimestamp("recorded_at_utc").toLocalDateTime().atOffset(ZoneOffset.UTC).toString()),id);
        return new Detail(value,events.stream().limit(100).toList(),events.size()>100,a.canManage());
    }
    private List<Recipient> audience(Access a,String segment,boolean lock){
        return audience(a,segment,lock,null);
    }
    private List<Recipient> audience(Access a,String segment,boolean lock,List<UUID> allowed){
        if(!Set.of("ALL","LOYALTY").contains(Objects.toString(segment,"")))throw new IllegalArgumentException("Selecciona audiencia de la campaña.");
        var args=new ArrayList<Object>(List.of(a.organization(),a.branch(),segment));
        String restricted="";
        if(allowed!=null){if(allowed.isEmpty())return List.of();restricted=" AND c.id IN ("+String.join(",",Collections.nCopies(allowed.size(),"?"))+")";args.addAll(allowed);}
        return jdbc.query("""
            SELECT c.id,p.revision FROM clients c JOIN crm_campaign_preferences p ON p.client_id=c.id AND p.branch_id=c.branch_id
            JOIN branches b ON b.id=c.branch_id AND b.organization_id=p.organization_id
            WHERE p.organization_id=? AND p.branch_id=? AND p.enabled=true AND c.status='ACTIVO' AND c.account_id IS NOT NULL
            AND NOT EXISTS(SELECT 1 FROM client_changes h WHERE h.client_id=c.id AND h.field_name='status' AND h.new_value LIKE 'INACTIVO!_EXPEDIENTE!_%' ESCAPE '!')
            AND (?='ALL' OR EXISTS(SELECT 1 FROM loyalty_balances l WHERE l.client_id=c.id AND l.enrolled=true))
            """+restricted+" ORDER BY c.id LIMIT 251"+(lock?" FOR UPDATE OF c,p":""),(r,n)->new Recipient(r.getObject(1,UUID.class),r.getInt(2)),args.toArray());
    }
    @Transactional(readOnly=true) public Audience preview(Authentication auth,UUID org,UUID branch,String segment){var a=access(auth,org,branch);int count=audience(a,segment,false).size();return new Audience(count,count>250,250,clock.instant().toString());}
    public Result command(Authentication auth,UUID org,UUID branch,UUID id,Command input){
        var a=access(auth,org,branch);if(!a.canManage())throw new AccessDeniedException("Solo un gerente con configuración de comunicaciones puede gestionar campañas.");
        if(input.requestId()==null||input.expectedRevision()<0||input.expectedRevision()>2147483646||!input.confirmed()||!Set.of("CREATE","EDIT","PUBLISH","CANCEL").contains(Objects.toString(input.action(),""))||(id==null)!=input.action().equals("CREATE"))throw new IllegalArgumentException("Confirma la operación de campaña.");
        String reason=text(input.reason(),8,300),title=text(input.title(),0,100),message=text(input.message(),0,1000,true);boolean form=Set.of("CREATE","EDIT").contains(input.action());
        if(form&&(title.length()<8||message.length()<10||input.expiresOn()==null||!Set.of("ALL","LOYALTY").contains(Objects.toString(input.segment(),""))))throw new IllegalArgumentException("Completa título, mensaje, segmento y caducidad.");
        if(id!=null)load(a,id,false);
        String hash=hash(a.organization(),a.branch(),id,input.expectedRevision(),input.action(),title,message,input.segment(),input.expiresOn(),reason);
        jdbc.update("INSERT INTO crm_campaign_commands(actor_account_id,request_id,payload_hash) VALUES (?,?,?) ON CONFLICT DO NOTHING",a.actor().getId(),input.requestId(),hash);
        var saved=jdbc.queryForList("SELECT * FROM crm_campaign_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",a.actor().getId(),input.requestId()).getFirst();
        if(!hash.equals(saved.get("payload_hash")))throw new ConflictException("Conserva el intento y su contenido original.");
        if(saved.get("campaign_id")!=null){var prior=load(a,(UUID)saved.get("campaign_id"),false);return new Result(input.requestId(),prior.id(),((Number)saved.get("result_revision")).intValue());}
        Campaign existing=id==null?null:load(a,id,true);
        if(existing==null&&input.expectedRevision()!=0||existing!=null&&(existing.revision()!=input.expectedRevision()||existing.status().equals("CANCELLED")||!input.action().equals("CANCEL")&&!existing.status().equals("DRAFT")))throw new ConflictException("La campaña o su revisión cambió. Actualiza antes de confirmar.");
        if(form&&(input.expiresOn().isBefore(today())||input.expiresOn().isAfter(today().plusDays(90))))throw new IllegalArgumentException("Caducidad entre hoy y90 días (Lima).");
        UUID target=id==null?UUID.randomUUID():id;int revision=existing==null?0:existing.revision()+1;
        String segment=form?input.segment():existing.segment();LocalDate expires=form?input.expiresOn():LocalDate.parse(existing.expiresOn());
        if(!form){title=existing.title();message=existing.message();}
        List<Recipient> recipients=List.of();String status=input.action().equals("CANCEL")?"CANCELLED":input.action().equals("PUBLISH")?"PUBLISHED":"DRAFT";
        if(input.action().equals("PUBLISH")){
            if(expires.isBefore(today()))throw new ConflictException("La campaña caducó. Revisa su fecha antes de publicar.");
            recipients=audience(a,segment,true);if(recipients.isEmpty()||recipients.size()>250)throw new ConflictException("La audiencia consentida debe contener entre1 y250 socios. No se publicó la campaña.");
            // A lock may have waited for a consent, transfer or loyalty change. Re-read only locked candidates with a fresh statement snapshot.
            recipients=audience(a,segment,false,recipients.stream().map(Recipient::client).toList());
            if(recipients.isEmpty())throw new ConflictException("La audiencia cambió durante la revisión. Consulta nuevamente antes de publicar.");
        }
        if(existing==null)jdbc.update("INSERT INTO crm_campaigns(id,organization_id,branch_id,title,message,segment,expires_on,status) VALUES (?,?,?,?,?,?,?,'DRAFT')",target,a.organization(),a.branch(),title,message,segment,expires);
        else jdbc.update("UPDATE crm_campaigns SET title=?,message=?,segment=?,expires_on=?,status=?,revision=?,recipient_count=?,published_at_utc=CASE WHEN ?='PUBLISHED' THEN (CURRENT_TIMESTAMP AT TIME ZONE 'UTC') ELSE published_at_utc END,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",title,message,segment,expires,status,revision,input.action().equals("PUBLISH")?recipients.size():existing.recipientCount(),status,target);
        if(!recipients.isEmpty())jdbc.batchUpdate("INSERT INTO crm_campaign_recipients(campaign_id,client_id,consent_revision) VALUES (?,?,?)",recipients,250,(statement,recipient)->{statement.setObject(1,target);statement.setObject(2,recipient.client());statement.setInt(3,recipient.consentRevision());});
        jdbc.update("INSERT INTO crm_campaign_events(id,campaign_id,revision,action,title,message,segment,expires_on,reason,actor_account_id) VALUES (?,?,?,?,?,?,?,?,?,?)",UUID.randomUUID(),target,revision,input.action(),title,message,segment,expires,reason,a.actor().getId());
        jdbc.update("UPDATE crm_campaign_commands SET campaign_id=?,result_revision=? WHERE actor_account_id=? AND request_id=?",target,revision,a.actor().getId(),input.requestId());
        audit.recordEvent(auth.getName(),"CRM_CAMPAIGN_"+input.action(),"CrmCampaign",target.toString(),"Revisión="+revision+"; audiencia="+recipients.size());
        return new Result(input.requestId(),target,revision);
    }
    private Preference preference(Own a){return jdbc.query("SELECT enabled,revision FROM crm_campaign_preferences WHERE client_id=? AND organization_id=? AND branch_id=?",(r,n)->new Preference(r.getBoolean(1),r.getInt(2),"CRM_IN_APP_V1"),a.client(),a.organization(),a.branch()).stream().findFirst().orElse(new Preference(false,0,"CRM_IN_APP_V1"));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ) public Feed ownFeed(Authentication auth){
        var a=own(auth);var pref=preference(a);if(!pref.enabled())return new Feed(pref,List.of(),false);
        var items=jdbc.query("""
            SELECT m.* FROM crm_campaigns m JOIN crm_campaign_recipients r ON r.campaign_id=m.id
            WHERE r.client_id=? AND m.organization_id=? AND m.branch_id=? AND m.status='PUBLISHED' AND m.expires_on>=? AND r.consent_revision=?
            AND (m.segment='ALL' OR EXISTS(SELECT 1 FROM loyalty_balances l WHERE l.client_id=r.client_id AND l.enrolled=true))
            ORDER BY m.published_at_utc DESC,m.id DESC LIMIT 11
            """,(r,n)->new Message("CAM-"+r.getObject("id",UUID.class).toString().substring(0,8).toUpperCase(Locale.ROOT),r.getString("title"),r.getString("message"),r.getDate("expires_on").toString()),a.client(),a.organization(),a.branch(),today(),pref.revision());
        return new Feed(pref,items.stream().limit(10).toList(),items.size()>10);
    }
    public ConsentResult consent(Authentication auth,Consent input){
        var a=own(auth);
        if(!Objects.equals(a.client(),input.expectedClientId())||!Objects.equals(a.organization(),input.expectedOrganizationId())||!Objects.equals(a.branch(),input.expectedBranchId()))throw new ConflictException("La afiliación cambió. Actualiza antes de confirmar tu preferencia.");
        if(input.requestId()==null||input.expectedRevision()<0||input.expectedRevision()>2147483646||!input.confirmed()||!"CRM_IN_APP_V1".equals(input.policyVersion()))throw new IllegalArgumentException("Confirma el consentimiento de novedades en la app.");
        String hash=hash(a.client(),a.organization(),a.branch(),input.enabled(),input.expectedRevision(),input.policyVersion());
        jdbc.update("INSERT INTO crm_campaign_consent_commands(actor_account_id,request_id,payload_hash,client_id) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",a.actor().getId(),input.requestId(),hash,a.client());
        var saved=jdbc.queryForList("SELECT * FROM crm_campaign_consent_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",a.actor().getId(),input.requestId()).getFirst();
        if(!hash.equals(saved.get("payload_hash")))throw new ConflictException("Conserva el contenido del intento anterior.");
        if(jdbc.queryForList("SELECT c.id FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=? AND c.branch_id=? AND b.organization_id=? AND c.account_id=? AND c.status='ACTIVO' FOR UPDATE OF c",a.client(),a.branch(),a.organization(),a.actor().getId()).isEmpty())throw new AccessDeniedException("Tu afiliación ya no está activa en esa sede.");
        rejectPrivacySuppression(a.client());
        if(saved.get("result_revision")!=null)return new ConsentResult(input.requestId(),a.client(),((Number)saved.get("result_revision")).intValue());
        jdbc.update("INSERT INTO crm_campaign_preferences(client_id,organization_id,branch_id) VALUES (?,?,?) ON CONFLICT DO NOTHING",a.client(),a.organization(),a.branch());
        var pref=preference(a);if(pref.revision()!=input.expectedRevision()||pref.enabled()==input.enabled())throw new ConflictException("Tu preferencia cambió. Consulta el estado actual.");
        jdbc.update("UPDATE crm_campaign_preferences SET enabled=?,revision=revision+1,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE client_id=? AND organization_id=? AND branch_id=?",input.enabled(),a.client(),a.organization(),a.branch());
        jdbc.update("INSERT INTO crm_campaign_consent_events(id,client_id,organization_id,branch_id,actor_account_id,enabled,revision,policy_version) VALUES (?,?,?,?,?,?,?,'CRM_IN_APP_V1')",UUID.randomUUID(),a.client(),a.organization(),a.branch(),a.actor().getId(),input.enabled(),pref.revision()+1);
        jdbc.update("UPDATE crm_campaign_consent_commands SET result_revision=? WHERE actor_account_id=? AND request_id=?",pref.revision()+1,a.actor().getId(),input.requestId());
        audit.recordEvent(auth.getName(),"CRM_IN_APP_CONSENT","Client",a.client().toString(),"Revisión="+(pref.revision()+1));
        return new ConsentResult(input.requestId(),a.client(),pref.revision()+1);
    }
    private void rejectPrivacySuppression(UUID client){if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM client_changes WHERE client_id=? AND field_name='status' AND new_value LIKE 'INACTIVO!_EXPEDIENTE!_%' ESCAPE '!')",Boolean.class,client)))throw new AccessDeniedException("El acceso de novedades está suspendido por una solicitud de privacidad. Contacta al responsable para revisar el expediente.");}
    private LocalDate today(){return LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));}
    private static String text(String value,int min,int max){return text(value,min,max,false);}
    private static String text(String value,int min,int max,boolean multiline){String text=value==null?"":value.trim();if(text.length()<min||text.length()>max||text.chars().anyMatch(c->Character.isISOControl(c)&&!(multiline&&(c==10||c==13))))throw new IllegalArgumentException("Revisa los textos de la campaña; utiliza texto simple sin datos privados.");return text;}
    private static String hash(Object... values){var result=new StringBuilder();for(var value:values){var text=String.valueOf(value);result.append(text.length()).append(':').append(text);}return OrderPaymentLedger.hash(result.toString());}
}
