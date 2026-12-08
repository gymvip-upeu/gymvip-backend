package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.entity.Account;
import com.gymvip.exception.*;
import com.gymvip.model.*;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.util.*;

@Service
public class StaffShiftSchedulingService {
    private static final ZoneId LIMA=ZoneId.of("America/Lima");
    private final JdbcTemplate jdbc;private final TenantScopeResolver tenants;private final AuditService audit;private final Clock clock;private final OperationalSchedule calendar;private final ScheduleChangeJournal journal;
    public StaffShiftSchedulingService(JdbcTemplate jdbc,TenantScopeResolver tenants,AuditService audit,Clock clock){this(jdbc,tenants,audit,clock,new ObjectMapper().findAndRegisterModules());}
    @org.springframework.beans.factory.annotation.Autowired
    public StaffShiftSchedulingService(JdbcTemplate jdbc,TenantScopeResolver tenants,AuditService audit,Clock clock,ObjectMapper mapper){this.jdbc=jdbc;this.tenants=tenants;this.audit=audit;this.clock=clock;this.calendar=new OperationalSchedule(jdbc);this.journal=new ScheduleChangeJournal(jdbc,mapper,clock);}
    private record Scope(Account actor,UUID organization,UUID branch,boolean manage){}
    public record Command(UUID requestId,int expectedRevision,String action,String shiftDate,String startTime,String endTime,String notes,String reason,boolean confirmed){}
    private Scope scope(Authentication auth,UUID requestedBranch,boolean write){return scope(auth,null,requestedBranch,write);}
    private Scope scope(Authentication auth,UUID requestedOrg,UUID requestedBranch,boolean write){
        var a=tenants.resolveActor(auth);
        if(!"ACTIVO".equals(a.getStatus())||a.isMustChangePassword()||a.isDirectoryOnly()||a.getRoles().stream().map(PermissionCatalog::canonicalRole).anyMatch(r->Set.of("CLIENTE","SOPORTE_PLATAFORMA").contains(r)))throw new AccessDeniedException("Tu cuenta no permite consultar turnos de personal.");
        String permission=write?"employees.create":"employees.read";
        if(!OrderFinanceScope.has(auth,permission)||!PermissionCatalog.hasPermission(a.getRoles(),permission))throw new AccessDeniedException("Tu cuenta no permite esta operación de turnos.");
        if(requestedBranch==null)throw new IllegalArgumentException("Selecciona una sede para consultar o modificar turnos.");
        UUID branch=tenants.effectiveBranchId(a,requestedBranch),org=jdbc.queryForObject("SELECT organization_id FROM branches WHERE id=?",UUID.class,branch);
        if(requestedOrg!=null&&!requestedOrg.equals(org))throw new AccessDeniedException("La sede no corresponde a la empresa seleccionada.");
        return new Scope(a,org,branch,OrderFinanceScope.has(auth,"employees.create")&&PermissionCatalog.hasPermission(a.getRoles(),"employees.create"));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> create(Authentication auth,UUID requestedBranch,UUID account,String day,String startText,String endText,String notes){
        var s=scope(auth,requestedBranch,true);var w=StaffShiftWindow.parse(day,startText,endText,notes,clock);
        calendar.lockOrganization(s.organization());
        if(!calendar.staffReady(s.organization(),s.branch(),account))throw new ScheduleConflictException(ScheduleIssue.STAFF_UNAVAILABLE);
        calendar.requireFreeShift(account,w.start(),w.end());
        UUID id=UUID.randomUUID();jdbc.update("INSERT INTO staff_shifts(id,account_id,branch_id,shift_date,start_time,end_time,notes) VALUES (?,?,?,?,?,?,?)",id,account,s.branch(),w.date(),w.from(),w.to(),w.notes());
        audit.recordEvent(auth.getName(),"HR_SHIFT_CREATED","StaffShift",id.toString(),"Turno programado; horario Lima, duración="+Duration.between(w.start(),w.end()).toMinutes());return Map.of("id",id,"status","PROGRAMADO");
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> list(Authentication auth,UUID branch){
        var s=scope(auth,branch,false);
        return jdbc.query("""
            SELECT t.*,CASE WHEN a.primary_branch_id=t.branch_id AND (a.organization_id IS NULL OR a.organization_id=b.organization_id)
                THEN COALESCE(NULLIF(trim(COALESCE(a.first_name,'')||' '||COALESCE(a.last_name,'')),''),a.email) ELSE 'Colaborador fuera de esta sede' END AS account_label,
              CASE WHEN a.primary_branch_id=t.branch_id AND (a.organization_id IS NULL OR a.organization_id=b.organization_id) THEN a.email ELSE 'Colaborador fuera de esta sede' END AS email,
              (a.status='ACTIVO' AND NOT a.must_change_password AND NOT a.directory_only AND a.primary_branch_id=t.branch_id AND (a.organization_id IS NULL OR a.organization_id=b.organization_id)
                AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id)
                AND NOT EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND upper(regexp_replace(r.role_id,'^ROLE_','','i')) IN ('CLIENTE','SUPER_ADMIN','SOPORTE_PLATAFORMA'))) AS target_ready
            FROM staff_shifts t JOIN branches b ON b.id=t.branch_id JOIN accounts a ON a.id=t.account_id
            WHERE t.branch_id=? AND b.organization_id=? ORDER BY t.shift_date DESC,t.start_time,t.id LIMIT 100
            """,(r,i)->{
                var item=new LinkedHashMap<String,Object>();item.put("organization_id",s.organization());item.put("id",r.getObject("id",UUID.class));item.put("account_id",r.getObject("account_id",UUID.class));item.put("branch_id",r.getObject("branch_id",UUID.class));
                var date=r.getObject("shift_date",LocalDate.class);var from=r.getObject("start_time",LocalTime.class);var to=r.getObject("end_time",LocalTime.class);String status=r.getString("status");
                item.put("shift_date",date.toString());item.put("start_time",from.toString());item.put("end_time",to.toString());item.put("notes",Objects.toString(r.getString("notes"),""));item.put("status",status);item.put("revision",r.getInt("revision"));item.put("email",r.getString("email"));item.put("account_label",r.getString("account_label"));
                boolean open=status.equals("PROGRAMADO")&&open(date,from,to);item.put("can_edit",s.manage()&&open&&r.getBoolean("target_ready"));item.put("can_cancel",s.manage()&&open);return item;
            },s.branch(),s.organization());
    }
    private Map<String,Object> row(Scope s,UUID id,boolean lock){return jdbc.queryForList("SELECT t.*,t.start_time::text AS start_text,t.end_time::text AS end_text FROM staff_shifts t WHERE id=? AND branch_id=?"+(lock?" FOR UPDATE":""),id,s.branch()).stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Turno no disponible en esta sede."));}
    private boolean open(LocalDate date,LocalTime from,LocalTime to){
        var end=(to.isBefore(from)?date.plusDays(1):date).atTime(to);long minutes=Duration.between(date.atTime(from),end).toMinutes();
        boolean valid=!from.equals(to)&&from.getSecond()==0&&to.getSecond()==0&&from.getNano()==0&&to.getNano()==0&&minutes>=15&&minutes<=960;
        return valid?end.isAfter(now()):!date.isBefore(now().toLocalDate().minusDays(1));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ScheduleChangeJournal.Result change(Authentication auth,UUID organization,UUID branch,UUID id,Command c){
        var s=scope(auth,organization,branch,true);String reason=ScheduleChangeJournal.validate(c.requestId(),c.expectedRevision(),c.reason(),c.confirmed());
        if(!Set.of("EDIT","CANCEL").contains(Objects.toString(c.action(),"")))throw new IllegalArgumentException("Selecciona editar o cancelar turno.");
        row(s,id,false);calendar.lockOrganization(s.organization());var saved=journal.begin(s.actor().getId(),s.organization(),s.branch(),"SHIFT",id,c.requestId(),c);if(saved!=null)return saved;
        var r=row(s,id,true);if(!"PROGRAMADO".equals(r.get("status"))||((Number)r.get("revision")).intValue()!=c.expectedRevision()||!open(LocalDate.parse(r.get("shift_date").toString()),LocalTime.parse(r.get("start_text").toString()),LocalTime.parse(r.get("end_text").toString())))throw new ConflictException("El turno cambió, terminó o ya fue cancelado. Actualiza antes de continuar.");
        UUID account=(UUID)r.get("account_id");boolean edit=c.action().equals("EDIT");StaffShiftWindow w=null;
        if(edit){w=StaffShiftWindow.parse(c.shiftDate(),c.startTime(),c.endTime(),c.notes(),clock);jdbc.queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",account);if(!calendar.staffReady(s.organization(),s.branch(),account))throw new ScheduleConflictException(ScheduleIssue.STAFF_UNAVAILABLE);calendar.requireFreeShift(account,w.start(),w.end(),id);if(w.date().toString().equals(r.get("shift_date").toString())&&w.from().equals(LocalTime.parse(r.get("start_text").toString()))&&w.to().equals(LocalTime.parse(r.get("end_text").toString()))&&w.notes().equals(Objects.toString(r.get("notes"),"")))throw new IllegalArgumentException("No hay cambios de turno para guardar.");}
        else if(c.shiftDate()!=null||c.startTime()!=null||c.endTime()!=null||c.notes()!=null)throw new IllegalArgumentException("Cancelar no modifica fecha, horario ni observaciones.");
        calendar.preserveShiftCoverage(id,account,s.branch(),now(),edit,edit?w.start():now(),edit?w.end():now());
        String before=snapshot(id);int revision=c.expectedRevision()+1;String status=edit?"PROGRAMADO":"CANCELADO";
        if(edit)jdbc.update("UPDATE staff_shifts SET shift_date=?,start_time=?,end_time=?,notes=?,revision=? WHERE id=?",w.date(),w.from(),w.to(),w.notes(),revision,id);
        else jdbc.update("UPDATE staff_shifts SET status='CANCELADO',revision=? WHERE id=?",revision,id);
        String message="Turno TRN-"+id.toString().substring(0,8).toUpperCase(Locale.ROOT)+(edit?" · Nuevo horario: "+human(w.start())+" a "+human(w.end())+" (Lima).":" cancelado. Consulta tus horarios actuales.");
        journal.event(s.actor().getId(),s.organization(),s.branch(),"SHIFT",id,revision,c.action(),reason,before,snapshot(id),account,edit?"Turno actualizado":"Turno cancelado",message);
        audit.recordEvent(auth.getName(),"HR_SHIFT_"+c.action(),"StaffShift",id.toString(),"Revisión="+revision);return journal.finish(s.actor().getId(),c.requestId(),"SHIFT",id,revision,status);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ScheduleChangeJournal.History history(Authentication auth,UUID organization,UUID branch,UUID id){var s=scope(auth,organization,branch,false);var r=row(s,id,false);return journal.history(s.organization(),s.branch(),"SHIFT",id,((Number)r.get("revision")).intValue());}
    private String snapshot(UUID id){return jdbc.queryForObject("SELECT to_jsonb(s)::text FROM staff_shifts s WHERE id=?",String.class,id);}
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),LIMA);}
    private static String human(LocalDateTime value){return value.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"));}
}