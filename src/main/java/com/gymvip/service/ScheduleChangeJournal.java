package com.gymvip.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ConflictException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.*;

/** Transactional journal only; resource authorization and scheduling rules belong to each service. */
public final class ScheduleChangeJournal {
    public record Result(UUID requestId,UUID resourceId,String kind,int revision,String status){}
    public record Change(int revision,String action,String reason,String recordedAt){}
    public record History(UUID organizationId,UUID branchId,String kind,UUID resourceId,int revision,List<Change> items,boolean hasMore){}
    private final JdbcTemplate jdbc;private final ObjectMapper mapper;private final Clock clock;
    ScheduleChangeJournal(JdbcTemplate jdbc,ObjectMapper mapper,Clock clock){this.jdbc=jdbc;this.mapper=mapper;this.clock=clock;}
    static String validate(UUID request,int revision,String reason,boolean confirmed){
        if(request==null||revision<0||revision>2147483646||!confirmed)throw new IllegalArgumentException("Actualiza y confirma el cambio de horario.");
        String value=reason==null?"":reason.trim();if(value.length()<8||value.length()>300||value.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Escribe un motivo entre8 y300 caracteres.");return value;
    }
    static LocalDateTime minute(String value){try{if(value==null||!value.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}"))throw new IllegalArgumentException();return LocalDateTime.parse(value);}catch(RuntimeException invalid){throw new IllegalArgumentException("Selecciona fecha y hora de Lima válidas, sin segundos ni zona horaria.");}}
    Result begin(UUID actor,UUID org,UUID branch,String kind,UUID resource,UUID request,Object input){
        String hash;try{hash=OrderPaymentLedger.hash(mapper.writeValueAsString(new Object[]{org,branch,kind,resource,input}));}catch(JsonProcessingException e){throw new IllegalStateException("No se pudo conservar el intento de horario.",e);}
        jdbc.update("INSERT INTO schedule_change_commands(actor_account_id,request_id,payload_hash,organization_id,branch_id,resource_kind,resource_id) VALUES (?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",actor,request,hash,org,branch,kind,resource);
        var r=jdbc.queryForList("SELECT * FROM schedule_change_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",actor,request).getFirst();
        if(!hash.equals(r.get("payload_hash")))throw new ConflictException("Recupera el mismo intento con su contenido y ámbito originales.");
        return r.get("result_revision")==null?null:new Result(request,resource,kind,((Number)r.get("result_revision")).intValue(),(String)r.get("result_status"));
    }
    Result finish(UUID actor,UUID request,String kind,UUID resource,int revision,String status){jdbc.update("UPDATE schedule_change_commands SET result_revision=?,result_status=? WHERE actor_account_id=? AND request_id=?",revision,status,actor,request);return new Result(request,resource,kind,revision,status);}
    void event(UUID actor,UUID org,UUID branch,String kind,UUID resource,int revision,String action,String reason,String before,String after,UUID target,String title,String message){
        UUID event=UUID.randomUUID();
        jdbc.update("INSERT INTO schedule_change_events(id,organization_id,branch_id,resource_kind,resource_id,revision,action,reason,before_snapshot,after_snapshot,actor_account_id,target_account_id,notice_title,notice_message,recorded_at_utc) VALUES (?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?,?,?)",event,org,branch,kind,resource,revision,action,reason,before,after,actor,target,title,message,LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC));
        SchedulePushQueue.staff(jdbc,event,target);
    }
    History history(UUID org,UUID branch,String kind,UUID resource,int revision){
        var events=jdbc.query("SELECT revision,action,reason,recorded_at_utc FROM schedule_change_events WHERE organization_id=? AND branch_id=? AND resource_kind=? AND resource_id=? ORDER BY revision DESC LIMIT 101",(r,i)->new Change(r.getInt("revision"),r.getString("action"),r.getString("reason"),r.getObject("recorded_at_utc",LocalDateTime.class).toInstant(ZoneOffset.UTC).toString()),org,branch,kind,resource);
        return new History(org,branch,kind,resource,revision,events.stream().limit(100).toList(),events.size()>100);
    }
}
