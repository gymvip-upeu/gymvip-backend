package com.gymvip.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

/** Own notice projection only: reading it does not acknowledge or mutate any schedule. */
@Service
public class ScheduleNoticeDetailService {
    public record Window(String startsAt,String endsAt){}
    public record Detail(String itemId,UUID accountId,String kind,String action,int eventRevision,int currentRevision,
            String currentStatus,String label,String branchName,String reservationStatus,String changedAt,
            Window before,Window announced,Window current){}
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver tenants;
    private final MemberWorkspaceService members;
    private final ScheduleChangeNoticeService notices;
    private final ObjectMapper mapper;
    public ScheduleNoticeDetailService(JdbcTemplate jdbc,TenantScopeResolver tenants,MemberWorkspaceService members,ScheduleChangeNoticeService notices,ObjectMapper mapper){
        this.jdbc=jdbc;this.tenants=tenants;this.members=members;this.notices=notices;this.mapper=mapper;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Detail load(String email,String itemId){
        if(itemId==null||!itemId.matches("(?:schedule:)?[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw unavailable();
        var actor=tenants.resolveActorByEmail(email);
        var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).toList();
        if(!"ACTIVO".equals(actor.getStatus())||actor.isMustChangePassword()||actor.isDirectoryOnly()||roles.stream().anyMatch(r->Set.of("SUPER_ADMIN","SOPORTE_PLATAFORMA").contains(r)))throw unavailable();
        ScheduleChangeNoticeService.AuthorizedEvent event;
        String reservation=null;
        if(itemId.startsWith("schedule:")){
            event=notices.authorizedEvent(email,itemId);
        }else{
            if(!roles.contains("CLIENTE"))throw unavailable();
            UUID id;try{id=UUID.fromString(itemId);}catch(IllegalArgumentException invalid){throw unavailable();}
            UUID client=members.ownClient(email);
            var rows=jdbc.queryForList("""
                SELECT n.*,r.status AS reservation_status FROM class_reservation_events e
                JOIN class_reservations r ON r.id=e.reservation_id
                JOIN clients c ON c.id=r.client_id AND c.status='ACTIVO'
                JOIN schedule_change_events n ON n.resource_kind='CLASS' AND n.resource_id=r.class_id AND n.revision=e.class_revision AND n.action='RESCHEDULE'
                WHERE e.id=? AND e.event_type='REPROGRAMADA' AND c.id=? AND c.account_id=?
                """,id,client,actor.getId());
            if(rows.isEmpty())throw unavailable();var row=rows.getFirst();
            var selected=tenants.memberScope(actor,members.registeredBranch(client),(UUID)row.get("organization_id"),(UUID)row.get("branch_id"));
            if(!Objects.equals(selected.organizationId(),row.get("organization_id"))||!Objects.equals(selected.branchId(),row.get("branch_id")))throw unavailable();
            event=new ScheduleChangeNoticeService.AuthorizedEvent(actor.getId(),(UUID)row.get("organization_id"),(UUID)row.get("branch_id"),"CLASS",(UUID)row.get("resource_id"),((Number)row.get("revision")).intValue(),"RESCHEDULE",row.get("before_snapshot").toString(),row.get("after_snapshot").toString(),((java.sql.Timestamp)row.get("recorded_at_utc")).toLocalDateTime());
            reservation=Objects.toString(row.get("reservation_status"),"");
        }
        boolean course=event.kind().equals("CLASS");
        var currentRows=jdbc.queryForList(course?"""
            SELECT c.revision,c.status,c.title AS label,b.name AS branch_name,to_jsonb(c)::text AS snapshot,c.trainer_account_id AS assigned
            FROM gym_classes c JOIN branches b ON b.id=c.branch_id AND b.status='ACTIVO'
            WHERE c.id=? AND c.branch_id=? AND b.organization_id=?
            """:"""
            SELECT s.revision,s.status,'Turno de trabajo' AS label,b.name AS branch_name,to_jsonb(s)::text AS snapshot,s.account_id AS assigned
            FROM staff_shifts s JOIN branches b ON b.id=s.branch_id AND b.status='ACTIVO'
            WHERE s.id=? AND s.branch_id=? AND b.organization_id=?
            """,event.resource(),event.branch(),event.organization());
        if(currentRows.isEmpty())throw unavailable();var current=currentRows.getFirst();
        if(itemId.startsWith("schedule:")&&!actor.getId().equals(current.get("assigned")))throw unavailable();
        int revision=((Number)current.get("revision")).intValue();if(revision<event.revision())throw unavailable();
        return new Detail(itemId,actor.getId(),event.kind(),event.action(),event.revision(),revision,Objects.toString(current.get("status")),Objects.toString(current.get("label")),Objects.toString(current.get("branch_name")),reservation,event.changedAt().toInstant(ZoneOffset.UTC).toString(),window(event.kind(),event.before()),window(event.kind(),event.after()),window(event.kind(),current.get("snapshot").toString()));
    }
    private Window window(String kind,String json){
        try{
            JsonNode row=mapper.readTree(json);LocalDateTime from,to;
            if(kind.equals("CLASS")){from=LocalDateTime.parse(row.path("starts_at").asText());int minutes=row.path("duration_minutes").asInt();if(minutes<1||minutes>480)return null;to=from.plusMinutes(minutes);}
            else{LocalDate day=LocalDate.parse(row.path("shift_date").asText());LocalTime start=LocalTime.parse(row.path("start_time").asText()),end=LocalTime.parse(row.path("end_time").asText());from=day.atTime(start);to=(end.isBefore(start)?day.plusDays(1):day).atTime(end);long minutes=Duration.between(from,to).toMinutes();if(minutes<15||minutes>960||start.getSecond()!=0||end.getSecond()!=0||start.getNano()!=0||end.getNano()!=0)return null;}
            var format=java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME;
            return new Window(from.atOffset(ZoneOffset.ofHours(-5)).format(format),to.atOffset(ZoneOffset.ofHours(-5)).format(format));
        }catch(Exception malformed){return null;}
    }
    public record PushEligibility(String itemId,UUID accountId,boolean eligible){}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public MemberWorkspaceService.MemberInboxItem notice(String email,String itemId){
        var context=load(email,itemId);
        var item=itemId.startsWith("schedule:")?notices.exactNotice(email,itemId):members.ownClassScheduleNotice(email,itemId);
        if(!context.accountId().toString().equals(item.accountId())||!itemId.equals(item.id()))throw unavailable();
        return item;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public PushEligibility pushEligibility(String email,String itemId){
        var d=load(email,itemId);
        boolean current=d.currentRevision()==d.eventRevision() && ("CANCEL".equals(d.action())?
            "CANCELADO".equals(d.currentStatus()):Set.of("PROGRAMADA","PROGRAMADO").contains(d.currentStatus()));
        boolean unread;
        if(itemId.startsWith("schedule:"))unread=notices.pushUnread(email,itemId);
        else unread=Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM class_reservation_events e JOIN class_reservations r ON r.id=e.reservation_id
            JOIN clients c ON c.id=r.client_id WHERE e.id=? AND c.account_id=? AND c.status='ACTIVO' AND c.consent_app
            AND e.event_type='REPROGRAMADA' AND r.status IN ('RESERVADA','LISTA_ESPERA')
            AND e.created_at>=CURRENT_TIMESTAMP-INTERVAL '24 hours'
            AND NOT EXISTS(SELECT 1 FROM member_inbox_reads m WHERE m.client_id=c.id AND m.item_id=e.id::text)
            AND NOT EXISTS(SELECT 1 FROM inbox_archives x WHERE x.account_id=c.account_id AND x.item_id=e.id::text))
            """,Boolean.class,UUID.fromString(itemId),d.accountId()));
        return new PushEligibility(itemId,d.accountId(),current&&unread);
    }
    private static ResourceNotFoundException unavailable(){return new ResourceNotFoundException("Este horario ya no está disponible para tu cuenta. Consulta al gimnasio.");}
}
