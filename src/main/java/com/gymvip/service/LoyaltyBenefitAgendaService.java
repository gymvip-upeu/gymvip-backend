package com.gymvip.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.service.LoyaltyBenefitAccess.Scope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class LoyaltyBenefitAgendaService {
    private final OperationalSchedule calendar;
    private static final ZoneId LIMA=ZoneId.of("America/Lima");
    private final JdbcTemplate jdbc;private final LoyaltyBenefitAccess access;private final LoyaltyBenefitAudience audience;
    private final TenantScopeResolver tenants;private final LoyaltyBenefitNoticeService notices;private final AuditService audit;private final ObjectMapper mapper;private final Clock clock;
    public LoyaltyBenefitAgendaService(JdbcTemplate jdbc,LoyaltyBenefitAccess access,LoyaltyBenefitAudience audience,TenantScopeResolver tenants,LoyaltyBenefitNoticeService notices,AuditService audit,ObjectMapper mapper,Clock clock){this.jdbc=jdbc;this.access=access;this.audience=audience;this.tenants=tenants;this.notices=notices;this.audit=audit;this.mapper=mapper;this.clock=clock;this.calendar=new OperationalSchedule(jdbc);}
    public record Appointment(UUID id,String code,String startsAt,String endsAt,String responsibleName,String status,int revision){}
    public record Entry(UUID requestId,String requestCode,int requestRevision,String requestStatus,String benefitTitle,String memberName,String branchName,String expiresOn,Appointment appointment,UUID responsibleId,boolean canManage,boolean canSchedule){}
    public record Page(UUID accountId,UUID organizationId,UUID branchId,String generatedAt,List<Entry> items,int page,boolean hasNext,boolean canManage,boolean assignedOnly,String today,String from,String until){}
    public record Candidate(UUID id,String name){}
    public record Candidates(List<Candidate> items,boolean hasMore){}
    public record Event(int revision,String action,String reason,String recordedAt){}
    public record Detail(Entry entry,List<Event> history,boolean hasMore){}
    public record Command(UUID requestId,String action,int expectedRequestRevision,int expectedAppointmentRevision,UUID responsibleId,LocalDateTime startsAtLima,Integer durationMinutes,String reason,boolean confirmed){}
    public record Result(UUID requestId,UUID appointmentId,int revision){}
    public record Availability(UUID accountId,UUID organizationId,UUID branchId,UUID requestId,int requestRevision,UUID appointmentId,int appointmentRevision,UUID responsibleId,String startsAtLima,int durationMinutes,String checkedAt,boolean available,List<com.gymvip.model.ScheduleIssue> issues){}
    private record Window(Instant start,Instant end){}
    private static final String SELECT="""
        SELECT r.id AS benefit_request_id,r.client_id,r.benefit_id,r.organization_id,r.branch_id,r.status AS request_status,r.revision AS request_revision,
          b.title,b.expires_on,s.name AS branch_name,c.status AS member_status,(c.branch_id=r.branch_id) AS same_branch,
          CASE WHEN c.branch_id=r.branch_id THEN COALESCE(NULLIF(trim(COALESCE(c.first_name,'')||' '||COALESCE(c.last_name,'')),''),'Miembro de la sede') ELSE 'Miembro fuera de esta sede' END AS member_name,
          a.id AS appointment_id,a.responsible_account_id,a.responsible_name,a.starts_at_utc,a.ends_at_utc,a.status AS appointment_status,a.revision AS appointment_revision
        FROM loyalty_benefit_requests r JOIN loyalty_benefits b ON b.id=r.benefit_id JOIN branches s ON s.id=r.branch_id JOIN clients c ON c.id=r.client_id
        LEFT JOIN loyalty_benefit_appointments a ON a.request_id=r.id WHERE r.organization_id=? AND r.branch_id=?
        """;
    private Scope scope(Authentication auth,UUID org,UUID branch){
        var actor=tenants.resolveActor(auth);if(!audience.active(actor))throw new AccessDeniedException("Activa tu cuenta antes de consultar la agenda.");
        if(audience.assigned(actor)&&!audience.operations(actor)){
            if(org==null||branch==null||!audience.inScope(actor,org,branch,true))throw new AccessDeniedException("Selecciona tu empresa y sede asignada.");
            return new Scope(actor,org,branch,null,false,false);
        }
        return access.staff(auth,org,branch);
    }
    private boolean assignedOnly(Scope s){return audience.assigned(s.actor())&&!audience.operations(s.actor());}
    private Map<String,Object> row(Scope s,UUID request){
        var args=new ArrayList<Object>(List.of(s.organization(),s.branch(),request));String query=SELECT+" AND r.id=?";
        if(assignedOnly(s)){query+=" AND a.responsible_account_id=?";args.add(s.actor().getId());}
        return jdbc.queryForList(query,args.toArray()).stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Solicitud no disponible en esta agenda."));
    }
    public static Appointment appointment(Map<String,Object> r){return r.get("appointment_id")==null?null:new Appointment((UUID)r.get("appointment_id"),"CIT-"+shortId((UUID)r.get("appointment_id")),instant(r.get("starts_at_utc")),instant(r.get("ends_at_utc")),(String)r.get("responsible_name"),(String)r.get("appointment_status"),((Number)r.get("appointment_revision")).intValue());}
    private Entry entry(Scope s,Map<String,Object> r){UUID id=(UUID)r.get("benefit_request_id");boolean open="REQUESTED".equals(r.get("request_status"));return new Entry(id,"CAN-"+shortId(id),((Number)r.get("request_revision")).intValue(),(String)r.get("request_status"),(String)r.get("title"),(String)r.get("member_name"),(String)r.get("branch_name"),r.get("expires_on").toString(),appointment(r),(UUID)r.get("responsible_account_id"),s.manage()&&open,s.manage()&&open&&Boolean.TRUE.equals(r.get("same_branch"))&&"ACTIVO".equals(r.get("member_status"))&&!LocalDate.parse(r.get("expires_on").toString()).isBefore(today()));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(Authentication auth,UUID org,UUID branch,LocalDate from,LocalDate until,int page){return list(auth,org,branch,from,until,page,false);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page assigned(Authentication auth,int page){
        var a=tenants.resolveActor(auth);if(!audience.assigned(a)||a.getPrimaryBranchId()==null)throw new AccessDeniedException("Tu cuenta no tiene una agenda asignada de sede.");
        return list(auth,tenants.effectiveOrganizationId(a,null),a.getPrimaryBranchId(),null,null,page,true);
    }
    private Page list(Authentication auth,UUID org,UUID branch,LocalDate from,LocalDate until,int page,boolean onlyAssigned){
        if(page<0||page>5000)throw new IllegalArgumentException("Revisa la página de agenda.");var s=scope(auth,org,branch);
        if(onlyAssigned){if(!audience.assigned(s.actor())||!audience.inScope(s.actor(),org,branch,true))throw new AccessDeniedException("La agenda asignada requiere personal activo de esta sede.");s=new Scope(s.actor(),s.organization(),s.branch(),null,false,false);}
        LocalDate start=from==null?today():from,end=until==null?start.plusDays(14):until;
        if(end.isBefore(start)||end.isAfter(start.plusDays(30)))throw new IllegalArgumentException("Selecciona un intervalo de hasta31 días (Lima).");
        var args=new ArrayList<Object>(List.of(s.organization(),s.branch(),utc(start.atStartOfDay()),utc(end.plusDays(1).atStartOfDay())));
        String query=SELECT+" AND a.starts_at_utc>=? AND a.starts_at_utc<?";
        if(onlyAssigned||assignedOnly(s)){query+=" AND a.responsible_account_id=?";args.add(s.actor().getId());}
        query+=" ORDER BY a.starts_at_utc,a.id LIMIT 26 OFFSET ?";args.add(page*25);
        var resolved=s;var items=jdbc.queryForList(query,args.toArray()).stream().map(r->entry(resolved,r)).toList();return new Page(s.actor().getId(),s.organization(),s.branch(),clock.instant().toString(),items.stream().limit(25).toList(),page,items.size()>25,s.manage(),onlyAssigned||assignedOnly(s),today().toString(),start.toString(),end.toString());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Detail detail(Authentication auth,UUID org,UUID branch,UUID request){var s=scope(auth,org,branch);var r=row(s,request);var e=entry(s,r);if(e.appointment()==null)return new Detail(e,List.of(),false);var events=jdbc.query("SELECT revision,action,reason,recorded_at_utc FROM loyalty_benefit_appointment_events WHERE appointment_id=? ORDER BY revision DESC LIMIT 101",(rs,n)->new Event(rs.getInt("revision"),rs.getString("action"),rs.getString("reason"),instant(rs.getTimestamp("recorded_at_utc"))),e.appointment().id());return new Detail(e,events.stream().limit(100).toList(),events.size()>100);}
    @Transactional(readOnly=true)
    public Candidates candidates(Authentication auth,UUID org,UUID branch,String search){
        var s=scope(auth,org,branch);if(!s.manage())throw new AccessDeniedException("Tu cuenta no permite asignar responsables.");
        String q=search==null?"":search.trim();if(q.length()<2||q.length()>80||q.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Escribe entre2 y80 caracteres del nombre.");
        String like="%"+q.toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%";
        var rows=jdbc.queryForList("""
            SELECT a.id,trim(COALESCE(a.first_name,'')||' '||COALESCE(a.last_name,'')) AS name FROM accounts a JOIN branches b ON b.id=a.primary_branch_id
            WHERE a.status='ACTIVO' AND NOT a.must_change_password AND NOT a.directory_only AND a.primary_branch_id=? AND b.organization_id=? AND b.status='ACTIVO'
              AND (a.organization_id IS NULL OR a.organization_id=b.organization_id)
              AND lower(trim(COALESCE(a.first_name,'')||' '||COALESCE(a.last_name,''))) LIKE ? ESCAPE '!'
              AND EXISTS(SELECT 1 FROM account_roles z WHERE z.account_id=a.id AND z.role_id IN ('ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','GERENTE_SEDE','RECEPCION','CAJERO','ENTRENADOR','ENTRENADOR_JEFE'))
              AND NOT EXISTS(SELECT 1 FROM account_roles z WHERE z.account_id=a.id AND z.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA','CLIENTE'))
            ORDER BY name,a.id LIMIT 21
            """,s.branch(),s.organization(),like);
        return new Candidates(rows.stream().limit(20).map(r->new Candidate((UUID)r.get("id"),Objects.toString(r.get("name"),"Responsable de sede"))).toList(),rows.size()>20);
    }
    @Transactional(readOnly=true)
    public Availability availability(Authentication auth,UUID org,UUID branch,UUID request,UUID responsibleId,LocalDateTime startsAtLima,int durationMinutes){
        var s=scope(auth,org,branch);if(!s.manage())throw new AccessDeniedException("Tu cuenta no permite programar beneficios.");
        var r=row(s,request);var e=entry(s,r);
        if(!e.canSchedule())throw new ConflictException("Actualiza la solicitud: el socio debe permanecer activo en esta sede y el beneficio vigente.");
        access.lockClient(s,(UUID)r.get("client_id"),false,false);window(r,startsAtLima,durationMinutes);
        if(responsibleId==null)throw new IllegalArgumentException("Selecciona responsable de esta sede.");
        var a=responsible(responsibleId);if(!audience.assigned(a)||!audience.inScope(a,s.organization(),s.branch(),true))throw new AccessDeniedException("Responsable no disponible en esta sede.");
        var issues=calendar.benefitIssues(s.organization(),s.branch(),(UUID)r.get("client_id"),responsibleId,startsAtLima,startsAtLima.plusMinutes(durationMinutes),e.appointment()==null?null:e.appointment().id());
        return new Availability(s.actor().getId(),s.organization(),s.branch(),request,e.requestRevision(),e.appointment()==null?null:e.appointment().id(),e.appointment()==null?0:e.appointment().revision(),responsibleId,startsAtLima.toString(),durationMinutes,clock.instant().toString(),issues.isEmpty(),issues);
    }
    private Window window(Map<String,Object> r,LocalDateTime local,Integer duration){
        if(local==null||duration==null||duration<15||duration>180||duration%15!=0||local.getSecond()!=0||local.getNano()!=0)throw new IllegalArgumentException("Selecciona hora de Lima y duración de15 a180 minutos en bloques de15.");
        var start=local.atZone(LIMA).toInstant();var end=start.plusSeconds(duration*60L);var expiry=LocalDate.parse(r.get("expires_on").toString());
        if(!start.isAfter(clock.instant())||start.isAfter(clock.instant().plusSeconds(90L*86400))||end.isAfter(expiry.plusDays(1).atStartOfDay(LIMA).toInstant()))throw new IllegalArgumentException("Programa una hora futura dentro de90 días y de la vigencia del beneficio.");
        return new Window(start,end);
    }
    public Result command(Authentication auth,UUID org,UUID branch,UUID request,Command c){
        var s=scope(auth,org,branch);if(!s.manage())throw new AccessDeniedException("Solo la operación autorizada puede programar beneficios.");
        if(c.requestId()==null||!c.confirmed()||c.expectedRequestRevision()<0||c.expectedRequestRevision()>2147483646||c.expectedAppointmentRevision()<0||c.expectedAppointmentRevision()>2147483646||!Set.of("SCHEDULE","CANCEL").contains(Objects.toString(c.action(),"")))throw new IllegalArgumentException("Revisa y confirma la operación de agenda.");
        String reason=c.reason()==null?"":c.reason().trim();if(reason.length()<8||reason.length()>300||reason.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Escribe un motivo entre8 y300 caracteres.");
        calendar.lockOrganization(s.organization());
        var first=row(s,request);String hash=OrderPaymentLedger.hash(json(List.of(s.organization(),s.branch(),request,c)));
        jdbc.update("INSERT INTO loyalty_benefit_appointment_commands(actor_account_id,request_id,payload_hash,organization_id,branch_id,benefit_request_id) VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING",s.actor().getId(),c.requestId(),hash,s.organization(),s.branch(),request);
        var saved=jdbc.queryForList("SELECT * FROM loyalty_benefit_appointment_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",s.actor().getId(),c.requestId()).getFirst();
        if(!hash.equals(saved.get("payload_hash")))throw new ConflictException("Recupera el mismo intento con su contenido original.");
        if(saved.get("result_id")!=null)return new Result(c.requestId(),(UUID)saved.get("result_id"),((Number)saved.get("result_revision")).intValue());
        boolean schedule=c.action().equals("SCHEDULE");
        if(schedule)access.lockClient(s,(UUID)first.get("client_id"),true,false);
        jdbc.queryForList("SELECT id FROM loyalty_benefits WHERE id=? FOR UPDATE",first.get("benefit_id"));
        jdbc.queryForList("SELECT id FROM loyalty_benefit_requests WHERE id=? FOR UPDATE",request);
        var r=row(s,request);var old=appointment(r);
        if(!"REQUESTED".equals(r.get("request_status"))||((Number)r.get("request_revision")).intValue()!=c.expectedRequestRevision()||(old==null?0:old.revision())!=c.expectedAppointmentRevision())throw new ConflictException("La solicitud o cita cambió. Actualiza antes de continuar.");
        UUID previous=(UUID)r.get("responsible_account_id"),id=old==null?UUID.randomUUID():old.id();int revision=old==null?0:old.revision()+1;
        if(schedule){
            if(c.responsibleId()==null)throw new IllegalArgumentException("Selecciona un responsable.");
            var interval=window(r,c.startsAtLima(),c.durationMinutes());var start=interval.start();var end=interval.end();
            var ids=new TreeSet<UUID>();ids.add(c.responsibleId());if(previous!=null)ids.add(previous);
            for(UUID account:ids)jdbc.queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",account);
            Account assigned=responsible(c.responsibleId());if(!audience.assigned(assigned)||!audience.inScope(assigned,s.organization(),s.branch(),true))throw new AccessDeniedException("El responsable debe ser personal activo de esta sede con el rol autorizado.");
            calendar.require(calendar.benefitIssues(s.organization(),s.branch(),(UUID)r.get("client_id"),c.responsibleId(),c.startsAtLima(),c.startsAtLima().plusMinutes(c.durationMinutes()),old==null?null:old.id()));
            String name=(Objects.toString(assigned.getFirstName(),"")+" "+Objects.toString(assigned.getLastName(),"")).trim();if(name.isBlank())name="Responsable de sede";
            jdbc.update("INSERT INTO loyalty_benefit_appointments(id,request_id,organization_id,branch_id,client_id,responsible_account_id,responsible_name,starts_at_utc,ends_at_utc,status,revision) VALUES (?,?,?,?,?,?,?,?,?,'SCHEDULED',?) ON CONFLICT(request_id) DO UPDATE SET responsible_account_id=EXCLUDED.responsible_account_id,responsible_name=EXCLUDED.responsible_name,starts_at_utc=EXCLUDED.starts_at_utc,ends_at_utc=EXCLUDED.ends_at_utc,status='SCHEDULED',revision=EXCLUDED.revision,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC')",id,request,s.organization(),s.branch(),r.get("client_id"),c.responsibleId(),name,timestamp(start),timestamp(end),revision);
        }else{
            if(c.responsibleId()!=null||c.startsAtLima()!=null||c.durationMinutes()!=null)throw new IllegalArgumentException("La anulación no modifica responsable ni horario.");
            if(old==null||!old.status().equals("SCHEDULED"))throw new ConflictException("No hay una cita programada para anular.");
            jdbc.update("UPDATE loyalty_benefit_appointments SET status='CANCELLED',revision=?,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",revision,id);
        }
        event(s.actor().getId(),id,revision,c.action(),reason);notices.appointment(request,id,revision,c.action(),previous);
        jdbc.update("UPDATE loyalty_benefit_appointment_commands SET result_id=?,result_revision=? WHERE actor_account_id=? AND request_id=?",id,revision,s.actor().getId(),c.requestId());
        audit.recordEvent(auth.getName(),"LOYALTY_APPOINTMENT_"+c.action(),"BENEFIT_APPOINTMENT",id.toString(),"Revisión="+revision);return new Result(c.requestId(),id,revision);
    }
    /** Caller holds the original benefit and request locks; no points are changed here. */
    public void requestClosing(UUID actor,UUID request,String action){
        var rows=jdbc.queryForList("SELECT * FROM loyalty_benefit_appointments WHERE request_id=? FOR UPDATE",request);if(rows.isEmpty()||!"SCHEDULED".equals(rows.getFirst().get("status")))return;
        var r=rows.getFirst();if(action.equals("FULFIL")&&((Timestamp)r.get("ends_at_utc")).toLocalDateTime().toInstant(ZoneOffset.UTC).isAfter(clock.instant()))throw new ConflictException("La cita aún no termina. Reprograma o anula la cita si el servicio se realizará sin horario.");
        int revision=Math.addExact(((Number)r.get("revision")).intValue(),1);UUID id=(UUID)r.get("id");jdbc.update("UPDATE loyalty_benefit_appointments SET status=?,revision=?,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",action.equals("FULFIL")?"COMPLETED":"CANCELLED",revision,id);
        event(actor,id,revision,action,"Cierre de la solicitud de beneficio");
    }
    private Account responsible(UUID id){var rows=jdbc.queryForList("SELECT * FROM accounts WHERE id=? AND NOT directory_only",id);if(rows.isEmpty())throw new ResourceNotFoundException("Responsable no disponible.");var r=rows.getFirst();var a=new Account();a.setId(id);a.setStatus((String)r.get("status"));a.setOrganizationId((UUID)r.get("organization_id"));a.setPrimaryBranchId((UUID)r.get("primary_branch_id"));a.setMustChangePassword(Boolean.TRUE.equals(r.get("must_change_password")));a.setFirstName((String)r.get("first_name"));a.setLastName((String)r.get("last_name"));a.setRoles(new HashSet<>(jdbc.queryForList("SELECT role_id FROM account_roles WHERE account_id=?",String.class,id)));return a;}
    private void event(UUID actor,UUID appointment,int revision,String action,String reason){var snapshot=jdbc.queryForList("SELECT * FROM loyalty_benefit_appointments WHERE id=?",appointment).getFirst();jdbc.update("INSERT INTO loyalty_benefit_appointment_events(id,appointment_id,revision,action,reason,snapshot,actor_account_id) VALUES (?,?,?,?,?,?::jsonb,?)",UUID.randomUUID(),appointment,revision,action,reason,json(snapshot),actor);}
    private String json(Object v){try{return mapper.writeValueAsString(v);}catch(JsonProcessingException e){throw new IllegalStateException("No se pudo conservar el historial de agenda.",e);}}
    private LocalDate today(){return LocalDate.now(clock.withZone(LIMA));}
    private static Timestamp timestamp(Instant value){return Timestamp.valueOf(value.atOffset(ZoneOffset.UTC).toLocalDateTime());}
    private static Timestamp utc(LocalDateTime value){return timestamp(value.atZone(LIMA).toInstant());}
    private static String instant(Object value){return ((Timestamp)value).toLocalDateTime().toInstant(ZoneOffset.UTC).toString();}
    private static String shortId(UUID value){return value.toString().substring(0,8).toUpperCase(Locale.ROOT);}
}
