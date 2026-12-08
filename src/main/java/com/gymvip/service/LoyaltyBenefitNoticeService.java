package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
@Transactional
public class LoyaltyBenefitNoticeService {
    private final JdbcTemplate jdbc;private final TenantScopeResolver tenants;private final LoyaltyBenefitAudience policy;
    public LoyaltyBenefitNoticeService(JdbcTemplate jdbc,TenantScopeResolver tenants,LoyaltyBenefitAudience policy){this.jdbc=jdbc;this.tenants=tenants;this.policy=policy;}
    private record View(Account actor,String predicate,List<Object> parameters){}
    private View view(String email){
        Account a=tenants.resolveActorByEmail(email);var args=new ArrayList<Object>();
        if(policy.excluded(a))return new View(a,"false",args);
        if(policy.member(a)){
            var clients=jdbc.queryForList("SELECT c.id,c.branch_id FROM clients c WHERE c.account_id=? AND c.status='ACTIVO'",a.getId());
            if(clients.size()!=1)return new View(a,"false",args);
            var c=clients.getFirst();UUID client=(UUID)c.get("id"),branch=(UUID)c.get("branch_id");
            try{var s=tenants.memberScope(a,branch);args.add(a.getId());args.add(client);args.add(s.organizationId());args.add(client);
                return new View(a,"n.target_kind='MEMBER' AND n.target_account_id=? AND r.client_id=? AND n.organization_id=? AND NOT EXISTS(SELECT 1 FROM client_changes x WHERE x.client_id=? AND x.field_name='status' AND x.new_value LIKE 'INACTIVO!_EXPEDIENTE!_%' ESCAPE '!')",args);
            }catch(org.springframework.security.access.AccessDeniedException ignored){return new View(a,"false",new ArrayList<>());}
        }
        if(!policy.operations(a)&&!policy.assigned(a))return new View(a,"false",args);
        UUID org;try{org=tenants.effectiveOrganizationId(a,null);}catch(org.springframework.security.access.AccessDeniedException ignored){return new View(a,"false",args);}
        boolean company=tenants.isCompanyWideRole(a)&&!policy.roles(a).contains("GERENTE_SEDE");
        args.add(org);String scope="n.organization_id=? AND b.status='ACTIVO'";
        if(!company){scope+=" AND n.branch_id=?";args.add(a.getPrimaryBranchId());}
        String direct="n.target_kind='ASSIGNEE' AND n.target_account_id=? AND n.branch_id=?";
        var directArgs=Arrays.<Object>asList(a.getId(),a.getPrimaryBranchId());
        if(policy.operations(a)){
            scope+=" AND ((n.target_kind='OPERATIONS' AND NOT EXISTS(SELECT 1 FROM loyalty_benefit_notices d WHERE d.source_kind=n.source_kind AND d.source_id=n.source_id AND d.source_revision=n.source_revision AND d.target_kind='ASSIGNEE' AND d.target_account_id=? AND d.branch_id=?)) OR ("+direct+"))";
            args.addAll(directArgs);args.addAll(directArgs);
        }else{scope+=" AND ("+direct+")";args.addAll(directArgs);}
        return new View(a,scope,args);
    }
    private static final String FROM=" FROM loyalty_benefit_notices n JOIN loyalty_benefit_requests r ON r.id=n.request_id JOIN branches b ON b.id=n.branch_id LEFT JOIN loyalty_benefit_notice_reads x ON x.notice_id=n.id AND x.account_id=? WHERE ";
    private static final String ARCHIVED="(x.archived_at_utc IS NOT NULL OR (x.read_at_utc IS NOT NULL AND n.created_at_utc < (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')-INTERVAL '30 days'))";
    private List<Object> parameters(View v){var args=new ArrayList<Object>();args.add(v.actor().getId());args.addAll(v.parameters());return args;}
    @Transactional(readOnly=true) public List<MemberWorkspaceService.MemberInboxItem> list(String email,boolean archived){
        var v=view(email);var args=parameters(v);args.add(archived);
        return jdbc.query("SELECT n.*,x.read_at_utc IS NOT NULL AS is_read"+FROM+"("+v.predicate()+") AND "+ARCHIVED+"=? ORDER BY (x.read_at_utc IS NULL) DESC,n.created_at_utc DESC,n.id LIMIT 100",(r,i)->new MemberWorkspaceService.MemberInboxItem("benefit:"+r.getObject("id"),v.actor().getId().toString(),r.getString("title"),r.getString("message"),"BENEFICIO",r.getTimestamp("created_at_utc").toLocalDateTime().toInstant(java.time.ZoneOffset.UTC).toString(),r.getBoolean("is_read"),archived,r.getBoolean("is_read")),args.toArray());
    }
    @Transactional(readOnly=true) public long unreadCount(String email){var v=view(email);Long count=jdbc.queryForObject("SELECT COUNT(*)"+FROM+"("+v.predicate()+") AND x.read_at_utc IS NULL AND NOT "+ARCHIVED,Long.class,parameters(v).toArray());return count==null?0:count;}
    private record Visible(View view,UUID id){}
    private Visible visible(String email,String item){
        UUID id;try{id=UUID.fromString(item.substring("benefit:".length()));}catch(RuntimeException ignored){throw new ResourceNotFoundException("Aviso de beneficio no disponible.");}
        var v=view(email);var args=parameters(v);args.add(id);
        if(jdbc.queryForList("SELECT n.id"+FROM+"("+v.predicate()+") AND n.id=?",args.toArray()).isEmpty())throw new ResourceNotFoundException("Aviso de beneficio no disponible.");return new Visible(v,id);
    }
    public Map<String,Object> markRead(String email,String item){var v=visible(email,item);jdbc.update("INSERT INTO loyalty_benefit_notice_reads(notice_id,account_id) VALUES (?,?) ON CONFLICT DO NOTHING",v.id(),v.view().actor().getId());return Map.of("itemId",item,"read",true);}
    public void archive(String email,String item){var v=visible(email,item);if(jdbc.update("UPDATE loyalty_benefit_notice_reads SET archived_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE notice_id=? AND account_id=?",v.id(),v.view().actor().getId())!=1)throw new IllegalArgumentException("Lee el aviso antes de archivarlo.");}
    public void request(UUID id,int revision,String action){
        publish(id,"REQUEST",id,revision,switch(action){case "REDEEM"->"Beneficio solicitado";case "FULFIL"->"Beneficio completado";default->"Beneficio cancelado";},null);
    }
    public void appointment(UUID request,UUID id,int revision,String action,UUID previousResponsible){publish(request,"APPOINTMENT",id,revision,action.equals("CANCEL")?"Cita de beneficio anulada":"Cita de beneficio programada",previousResponsible);}
    private void publish(UUID request,String source,UUID sourceId,int revision,String title,UUID previous){
        var r=jdbc.queryForList("SELECT r.organization_id,r.branch_id,c.account_id,a.responsible_account_id,a.starts_at_utc,s.name AS branch_name,b.title AS benefit_title FROM loyalty_benefit_requests r JOIN clients c ON c.id=r.client_id JOIN branches s ON s.id=r.branch_id JOIN loyalty_benefits b ON b.id=r.benefit_id LEFT JOIN loyalty_benefit_appointments a ON a.request_id=r.id WHERE r.id=?",request).getFirst();
        String text="Solicitud CAN-"+request.toString().substring(0,8).toUpperCase(Locale.ROOT)+" · "+shortText(r.get("benefit_title"))+" · Sede: "+shortText(r.get("branch_name"))+". "+title+". Consulta los detalles en Beneficios.";
        if(source.equals("APPOINTMENT")&&r.get("starts_at_utc")!=null)text+=" Hora de Lima: "+((java.sql.Timestamp)r.get("starts_at_utc")).toLocalDateTime().atOffset(java.time.ZoneOffset.UTC).atZoneSameInstant(java.time.ZoneId.of("America/Lima")).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"))+".";
        insert(request,source,sourceId,revision,r,"OPERATIONS",null,title,text);
        if(r.get("account_id")!=null)insert(request,source,sourceId,revision,r,"MEMBER",(UUID)r.get("account_id"),title,text);
        var assigned=new HashSet<UUID>();if(r.get("responsible_account_id")!=null)assigned.add((UUID)r.get("responsible_account_id"));if(previous!=null)assigned.add(previous);
        for(UUID account:assigned)insert(request,source,sourceId,revision,r,"ASSIGNEE",account,title,text);
    }
    private static String shortText(Object value){String text=Objects.toString(value,"");return text.substring(0,Math.min(text.length(),100));}
    private void insert(UUID request,String source,UUID sourceId,int revision,Map<String,Object> r,String target,UUID account,String title,String text){jdbc.update("INSERT INTO loyalty_benefit_notices(id,request_id,source_kind,source_id,source_revision,organization_id,branch_id,target_kind,target_account_id,title,message) VALUES (?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",UUID.randomUUID(),request,source,sourceId,revision,r.get("organization_id"),r.get("branch_id"),target,account,title,text);}
}
