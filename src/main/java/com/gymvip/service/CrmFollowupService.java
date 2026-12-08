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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional
public class CrmFollowupService {
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","AUDITOR_EMPRESA");
    private static final Set<String> MANAGERS=Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE");
    private static final Set<String> CATEGORIES=Set.of("RENEWAL","ATTENDANCE","GENERAL");
    private final JdbcTemplate jdbc; private final TenantScopeResolver tenants; private final AuditService audit; private final Clock clock;
    public CrmFollowupService(JdbcTemplate jdbc,TenantScopeResolver tenants,AuditService audit,Clock clock){this.jdbc=jdbc;this.tenants=tenants;this.audit=audit;this.clock=clock;}
    private record Access(Account actor,TenantScopeResolver.OperationalScope scope,boolean canCreate,boolean team,boolean manager) {}
    public record Candidate(UUID id,String name,String code) {}
    public record Task(UUID id,String code,UUID clientId,String memberName,String memberCode,boolean memberAvailable,String ownerName,boolean mine,String title,String category,String dueDate,String status,int revision,boolean canChange) {}
    public record Page(List<Task> items,int page,int size,boolean hasNext,boolean canCreate,boolean canTeam,String today) {}
    public record Event(String action,int revision,String title,String category,String dueDate,String status,String reason,String recordedAt) {}
    public record Detail(Task task,List<Event> history,boolean hasMore) {}
    public record Result(UUID requestId,UUID taskId,int revision) {}
    public record Command(UUID requestId,int expectedRevision,UUID clientId,String action,String title,String category,LocalDate dueDate,String reason) {}

    private Access access(Authentication auth,UUID org,UUID branch){
        var actor=tenants.resolveActor(auth);var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,READ) || roles.contains("SOPORTE_PLATAFORMA") || !OrderFinanceScope.has(auth,"members.read"))throw new AccessDeniedException("No tienes acceso al seguimiento de miembros.");
        if(branch==null || roles.contains("SUPER_ADMIN") && org==null)throw new IllegalArgumentException("Selecciona empresa y sede para consultar seguimiento.");
        var scope=tenants.operationalScopeForActor(actor,org,branch);
        boolean manager=!Collections.disjoint(roles,MANAGERS) && (!roles.contains("GERENTE_SEDE") || branch.equals(actor.getPrimaryBranchId()));
        boolean create=!roles.contains("SUPER_ADMIN") && OrderFinanceScope.has(auth,"members.update") && (!roles.contains("GERENTE_SEDE") || branch.equals(actor.getPrimaryBranchId())) && (manager || roles.contains("RECEPCION") || roles.contains("CAJERO"));
        if(!branch.equals(scope.branchId()))throw new AccessDeniedException("Selecciona una sede autorizada.");
        return new Access(actor,scope,create,manager || roles.contains("SUPER_ADMIN") || roles.contains("AUDITOR_EMPRESA"),manager);
    }
    private static final String SELECT="""
            SELECT t.*,CASE WHEN c.branch_id=t.branch_id THEN c.first_name||' '||c.last_name ELSE 'Miembro fuera de esta sede' END AS member_name,
              CASE WHEN c.branch_id=t.branch_id THEN c.member_code END AS member_code,
              CASE WHEN c.branch_id=t.branch_id THEN c.status ELSE 'OUT_OF_SCOPE' END AS member_status,
              t.owner_label AS owner_name
            FROM crm_followups t JOIN clients c ON c.id=t.client_id
            JOIN branches b ON b.id=t.branch_id AND b.organization_id=t.organization_id
            WHERE t.organization_id=? AND t.branch_id=?
            """;
    @Transactional(readOnly=true)
    public Page list(Authentication auth,UUID org,UUID branch,String status,String owner,String query,int page,int size){
        Access access=access(auth,org,branch);query=text(query,0,100);status=status==null?"OPEN":status;owner=owner==null?"MINE":owner;
        if(owner.equals("TEAM") && !access.team())throw new AccessDeniedException("Tu cuenta solo permite consultar tus propios seguimientos.");
        if(!Set.of("OPEN","DONE","CANCELLED","ALL").contains(status) || !Set.of("MINE","TEAM").contains(owner)
            || page<0 || page>5000 || size<1 || size>50)throw new IllegalArgumentException("Revisa estado, responsable y página del seguimiento.");
        String like=like(query);
        var rows=jdbc.query(SELECT+" AND (?='ALL' OR t.status=?) AND (? OR t.owner_account_id=?) AND (?='' OR lower(t.title) LIKE ? ESCAPE '!' OR (c.branch_id=t.branch_id AND (lower(c.first_name||' '||c.last_name) LIKE ? ESCAPE '!' OR lower(COALESCE(c.member_code,'')) LIKE ? ESCAPE '!'))) ORDER BY t.due_date,t.created_at_utc,t.id LIMIT ? OFFSET ?",
                (r,n)->task(r,access),access.scope().organizationId(),branch,status,status,owner.equals("TEAM"),access.actor().getId(),query,like,like,like,size+1,page*size);
        return new Page(rows.stream().limit(size).toList(),page,size,rows.size()>size,access.canCreate(),access.team(),today().toString());
    }
    @Transactional(readOnly=true)
    public List<Candidate> candidates(Authentication auth,UUID org,UUID branch,String query){
        Access access=access(auth,org,branch);if(!access.canCreate())throw new AccessDeniedException("Tu cuenta no permite crear seguimientos.");
        query=text(query,2,80);String like=like(query);
        return jdbc.query("SELECT c.id,c.first_name||' '||c.last_name,c.member_code FROM clients c JOIN branches b ON b.id=c.branch_id WHERE b.organization_id=? AND c.branch_id=? AND c.status='ACTIVO' AND (lower(c.first_name||' '||c.last_name) LIKE ? ESCAPE '!' OR lower(COALESCE(c.member_code,'')) LIKE ? ESCAPE '!') ORDER BY c.last_name,c.first_name,c.id LIMIT 20",
                (r,n)->new Candidate(r.getObject(1,UUID.class),r.getString(2),r.getString(3)),access.scope().organizationId(),branch,like,like);
    }
    private Task load(Access access,UUID id,boolean lock){
        return jdbc.query(SELECT+" AND t.id=? AND (? OR t.owner_account_id=?)"+(lock?" FOR UPDATE OF t":""),(r,n)->task(r,access),access.scope().organizationId(),access.scope().branchId(),id,access.team(),access.actor().getId()).stream().findFirst()
                .orElseThrow(()->new ResourceNotFoundException("Seguimiento no disponible en esta cuenta y sede."));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Detail detail(Authentication auth,UUID org,UUID branch,UUID id){
        Access access=access(auth,org,branch);Task task=load(access,id,false);
        var events=jdbc.query("SELECT * FROM crm_followup_events WHERE followup_id=? ORDER BY revision DESC LIMIT 101",(r,n)->new Event(r.getString("action"),r.getInt("revision"),r.getString("title"),r.getString("category"),r.getDate("due_date").toString(),r.getString("status"),r.getString("reason"),r.getTimestamp("recorded_at_utc").toLocalDateTime().atOffset(ZoneOffset.UTC).toString()),id);
        return new Detail(task,events.stream().limit(100).toList(),events.size()>100);
    }
    public Result command(Authentication auth,UUID org,UUID branch,UUID id,Command input){
        Access access=access(auth,org,branch);if(!access.canCreate())throw new AccessDeniedException("Tu cuenta no permite modificar seguimientos.");
        if(input.requestId()==null || input.clientId()==null || input.expectedRevision()<0 || input.expectedRevision()>2147483646 || !Set.of("CREATE","EDIT","DONE","CANCEL").contains(Objects.toString(input.action(),"")) || (id==null)!=input.action().equals("CREATE"))throw new IllegalArgumentException("Revisa la operación de seguimiento.");
        String title=text(input.title(),0,140),category=text(input.category(),0,20),reason=text(input.reason(),8,500);
        boolean form=Set.of("CREATE","EDIT").contains(input.action());
        if(form && (title.length()<8 || !CATEGORIES.contains(category) || input.dueDate()==null || input.dueDate().isAfter(today().plusDays(366))))throw new IllegalArgumentException("Indica título (8–140), categoría y fecha hasta un año.");
        if(id!=null && !load(access,id,false).clientId().equals(input.clientId()))throw new ConflictException("El miembro no coincide con la tarea seleccionada.");
        String hash=hash(access.scope().organizationId(),branch,id,input.requestId(),input.clientId(),input.expectedRevision(),input.action(),title,category,input.dueDate(),reason);
        jdbc.update("INSERT INTO crm_followup_commands(actor_account_id,request_id,payload_hash) VALUES (?,?,?) ON CONFLICT DO NOTHING",access.actor().getId(),input.requestId(),hash);
        var saved=jdbc.queryForList("SELECT * FROM crm_followup_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",access.actor().getId(),input.requestId()).getFirst();
        if(!hash.equals(saved.get("payload_hash")))throw new ConflictException("Conserva el contenido y la identidad del intento original.");
        if(saved.get("followup_id")!=null){Task existing=load(access,(UUID)saved.get("followup_id"),false);if(!existing.mine() && !access.manager())throw new AccessDeniedException("Solo el responsable o gerente puede recuperar este cambio.");return new Result(input.requestId(),existing.id(),((Number)saved.get("result_revision")).intValue());}
        // Only lock an active member inside the authorized scope; historical cancellation never locks their new company/sede.
        if(!input.action().equals("CANCEL") && jdbc.queryForList("SELECT c.id FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=? AND c.branch_id=? AND b.organization_id=? AND c.status='ACTIVO' FOR UPDATE OF c",input.clientId(),branch,access.scope().organizationId()).isEmpty())throw new AccessDeniedException("El miembro ya no está activo en esta sede. Solo puedes cancelar su tarea histórica.");
        Task existing=id==null?null:load(access,id,true);
        if(existing!=null && (!existing.clientId().equals(input.clientId()) || !existing.canChange() || existing.revision()!=input.expectedRevision()))throw new ConflictException("La tarea, responsable o revisión cambió. Actualiza antes de modificarla.");
        if(existing==null && input.expectedRevision()!=0 || form && input.dueDate().isBefore(today()) && (existing==null || !input.dueDate().toString().equals(existing.dueDate())))throw new IllegalArgumentException("Selecciona una fecha actual o futura para el seguimiento.");
        UUID target=id==null?UUID.randomUUID():id;int revision=existing==null?0:existing.revision()+1;
        String state=input.action().equals("DONE")?"DONE":input.action().equals("CANCEL")?"CANCELLED":"OPEN";
        if(!form){title=existing.title();category=existing.category();}
        LocalDate due=form?input.dueDate():LocalDate.parse(existing.dueDate());
        if(state.equals("OPEN") && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM crm_followups WHERE organization_id=? AND branch_id=? AND client_id=? AND category=? AND due_date=? AND status='OPEN' AND id<>?)",Boolean.class,access.scope().organizationId(),branch,input.clientId(),category,due,target)))throw new ConflictException("Ya existe un seguimiento abierto de esa categoría para el miembro en esa fecha.");
        if(existing==null){String ownerLabel=jdbc.queryForObject("SELECT COALESCE(NULLIF(trim(COALESCE(first_name,'')||' '||COALESCE(last_name,'')),''),'Colaborador') FROM accounts WHERE id=?",String.class,access.actor().getId());jdbc.update("INSERT INTO crm_followups(id,organization_id,branch_id,client_id,owner_account_id,owner_label,category,title,due_date,status) VALUES (?,?,?,?,?,?,?,?,?,'OPEN')",target,access.scope().organizationId(),branch,input.clientId(),access.actor().getId(),ownerLabel,category,title,due);}
        else jdbc.update("UPDATE crm_followups SET category=?,title=?,due_date=?,status=?,revision=?,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",category,title,due,state,revision,target);
        jdbc.update("INSERT INTO crm_followup_events(id,followup_id,action,revision,title,category,due_date,status,reason,actor_account_id) VALUES (?,?,?,?,?,?,?,?,?,?)",UUID.randomUUID(),target,input.action(),revision,title,category,due,state,reason,access.actor().getId());
        jdbc.update("UPDATE crm_followup_commands SET followup_id=?,result_revision=? WHERE actor_account_id=? AND request_id=?",target,revision,access.actor().getId(),input.requestId());
        audit.recordEvent(auth.getName(),"CRM_"+input.action(),"CrmFollowup",target.toString(),"Revisión="+revision+"; categoría="+category);
        return new Result(input.requestId(),target,revision);
    }
    private Task task(ResultSet r,Access access)throws SQLException{boolean mine=access.actor().getId().equals(r.getObject("owner_account_id",UUID.class));UUID id=r.getObject("id",UUID.class);return new Task(id,"SEG-"+id.toString().substring(0,8).toUpperCase(Locale.ROOT),r.getObject("client_id",UUID.class),r.getString("member_name"),r.getString("member_code"),r.getString("member_status").equals("ACTIVO"),r.getString("owner_name"),mine,r.getString("title"),r.getString("category"),r.getDate("due_date").toString(),r.getString("status"),r.getInt("revision"),access.canCreate() && (mine || access.manager()) && r.getString("status").equals("OPEN"));}
    private LocalDate today(){return LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));}
    private static String text(String value,int min,int max){String result=value==null?"":value.trim();if(result.length()<min || result.length()>max || result.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Revisa título, categoría y motivo del seguimiento.");return result;}
    private static String like(String value){return "%"+value.toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%";}
    private static String hash(Object... values){StringBuilder joined=new StringBuilder();for(Object value:values){String text=String.valueOf(value);joined.append(text.length()).append(':').append(text);}return OrderPaymentLedger.hash(joined.toString());}
}
