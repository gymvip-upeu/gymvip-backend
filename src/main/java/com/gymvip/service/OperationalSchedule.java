package com.gymvip.service;

import com.gymvip.exception.ScheduleConflictException;
import com.gymvip.model.ScheduleIssue;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/** Shared persistence policy. Callers authorize scope and acquire the gate BEFORE domain locks. */
public final class OperationalSchedule {
    private static final ZoneId LIMA=ZoneId.of("America/Lima");
    private final JdbcTemplate jdbc;
    public OperationalSchedule(JdbcTemplate jdbc){this.jdbc=jdbc;}

    public void lockOrganization(UUID organization){
        if(organization==null||!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("La programación requiere una transacción y una empresa autorizada.");
        Integer isolation=TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if(isolation==null)isolation=jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Integer>)java.sql.Connection::getTransactionIsolation);
        if(TransactionSynchronizationManager.isCurrentTransactionReadOnly()||!Objects.equals(isolation,java.sql.Connection.TRANSACTION_READ_COMMITTED))throw new IllegalStateException("La programación requiere una transacción de escritura READ_COMMITTED.");
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",rs->{},"gymvip:operational-schedule:"+organization);
    }
    public boolean staffReady(UUID organization,UUID branch,UUID account){
        if(account==null)return false;
        return exists("""
            SELECT EXISTS(SELECT 1 FROM accounts a JOIN branches b ON b.id=a.primary_branch_id
            WHERE a.id=? AND a.primary_branch_id=? AND b.organization_id=? AND b.status='ACTIVO'
              AND (a.organization_id IS NULL OR a.organization_id=b.organization_id)
              AND a.status='ACTIVO' AND NOT a.must_change_password AND NOT a.directory_only
              AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id)
              AND NOT EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id
                  AND upper(regexp_replace(r.role_id,'^ROLE_','','i')) IN ('CLIENTE','SUPER_ADMIN','SOPORTE_PLATAFORMA')))
            """,account,branch,organization);
    }
    private static final String SHIFT_END="(s.shift_date+s.end_time+CASE WHEN s.end_time<s.start_time THEN INTERVAL '1 day' ELSE INTERVAL '0 days' END)";
    private static final String VALID_SHIFT="s.start_time<>s.end_time AND EXTRACT(SECOND FROM s.start_time)=0 AND EXTRACT(SECOND FROM s.end_time)=0 AND EXTRACT(EPOCH FROM ("+SHIFT_END+"-(s.shift_date+s.start_time))) BETWEEN 900 AND 57600";
    public boolean coveredByShift(UUID organization,UUID branch,UUID account,LocalDateTime start,LocalDateTime end){
        return exists("SELECT EXISTS(SELECT 1 FROM staff_shifts s JOIN branches b ON b.id=s.branch_id WHERE s.account_id=? AND s.branch_id=? AND b.organization_id=? AND b.status='ACTIVO' AND s.status='PROGRAMADO' AND "+VALID_SHIFT+" AND (s.shift_date+s.start_time)<=? AND "+SHIFT_END+">=?)",account,branch,organization,start,end);
    }
    public List<ScheduleIssue> classIssues(UUID organization,UUID branch,UUID trainer,LocalDateTime start,LocalDateTime end,UUID excludeClass){
        var issues=new ArrayList<ScheduleIssue>();
        if(!staffReady(organization,branch,trainer)){issues.add(ScheduleIssue.STAFF_UNAVAILABLE);return issues;}
        if(!coveredByShift(organization,branch,trainer,start,end))issues.add(ScheduleIssue.SHIFT_REQUIRED);
        if(exists("SELECT EXISTS(SELECT 1 FROM gym_classes c WHERE c.trainer_account_id=? AND c.status='PROGRAMADA' AND (?::uuid IS NULL OR c.id<>?) AND c.starts_at<? AND c.starts_at+c.duration_minutes*INTERVAL '1 minute'>?)",trainer,excludeClass,excludeClass,end,start))issues.add(ScheduleIssue.STAFF_CLASS_CONFLICT);
        if(benefitOverlap(trainer,null,null,start,end))issues.add(ScheduleIssue.STAFF_BENEFIT_CONFLICT);
        return issues;
    }
    public List<ScheduleIssue> benefitIssues(UUID organization,UUID branch,UUID client,UUID responsible,LocalDateTime start,LocalDateTime end,UUID excludeAppointment){
        var issues=new ArrayList<ScheduleIssue>();
        if(!staffReady(organization,branch,responsible)){issues.add(ScheduleIssue.STAFF_UNAVAILABLE);return issues;}
        if(!coveredByShift(organization,branch,responsible,start,end))issues.add(ScheduleIssue.SHIFT_REQUIRED);
        if(exists("SELECT EXISTS(SELECT 1 FROM gym_classes c WHERE c.trainer_account_id=? AND c.status='PROGRAMADA' AND c.starts_at<? AND c.starts_at+c.duration_minutes*INTERVAL '1 minute'>?)",responsible,end,start))issues.add(ScheduleIssue.STAFF_CLASS_CONFLICT);
        if(benefitOverlap(responsible,null,excludeAppointment,start,end))issues.add(ScheduleIssue.STAFF_BENEFIT_CONFLICT);
        if(memberClassOverlap(client,null,start,end))issues.add(ScheduleIssue.MEMBER_CLASS_CONFLICT);
        if(benefitOverlap(null,client,excludeAppointment,start,end))issues.add(ScheduleIssue.MEMBER_BENEFIT_CONFLICT);
        return issues;
    }
    public boolean memberConflict(UUID client,UUID excludeClass,LocalDateTime start,LocalDateTime end){return memberClassOverlap(client,excludeClass,start,end)||benefitOverlap(null,client,null,start,end);}
    private boolean memberClassOverlap(UUID client,UUID excludeClass,LocalDateTime start,LocalDateTime end){
        return exists("SELECT EXISTS(SELECT 1 FROM class_reservations r JOIN gym_classes c ON c.id=r.class_id WHERE r.client_id=? AND r.status='RESERVADA' AND c.status='PROGRAMADA' AND (?::uuid IS NULL OR c.id<>?) AND c.starts_at<? AND c.starts_at+c.duration_minutes*INTERVAL '1 minute'>?)",client,excludeClass,excludeClass,end,start);
    }
    private boolean benefitOverlap(UUID responsible,UUID client,UUID exclude,LocalDateTime start,LocalDateTime end){
        return exists("SELECT EXISTS(SELECT 1 FROM loyalty_benefit_appointments a WHERE a.status='SCHEDULED' AND (?::uuid IS NULL OR a.id<>?) AND "+(responsible!=null?"a.responsible_account_id=?":"a.client_id=?")+" AND a.starts_at_utc<? AND a.ends_at_utc>?)",exclude,exclude,responsible!=null?responsible:client,utc(end),utc(start));
    }
    public void require(List<ScheduleIssue> issues){if(!issues.isEmpty())throw new ScheduleConflictException(issues.getFirst());}
    public void requireFreeShift(UUID account,LocalDateTime start,LocalDateTime end){
        requireFreeShift(account,start,end,null);
    }
    public void requireFreeShift(UUID account,LocalDateTime start,LocalDateTime end,UUID excludeShift){
        if(exists("SELECT EXISTS(SELECT 1 FROM staff_shifts s WHERE s.account_id=? AND s.status='PROGRAMADO' AND (?::uuid IS NULL OR s.id<>?) AND s.shift_date BETWEEN ? AND ? AND NOT ("+VALID_SHIFT+"))",account,excludeShift,excludeShift,start.toLocalDate().minusDays(1),end.toLocalDate()))throw new ScheduleConflictException(ScheduleIssue.SHIFT_REVIEW);
        if(exists("SELECT EXISTS(SELECT 1 FROM staff_shifts s WHERE s.account_id=? AND s.status='PROGRAMADO' AND (?::uuid IS NULL OR s.id<>?) AND (s.shift_date+s.start_time)<? AND "+SHIFT_END+">?)",account,excludeShift,excludeShift,end,start))throw new ScheduleConflictException(ScheduleIssue.SHIFT_OVERLAP);
    }
    public void preserveShiftCoverage(UUID shift,UUID account,UUID branch,LocalDateTime now,boolean replace,LocalDateTime newStart,LocalDateTime newEnd){
        String coverage="s.account_id=? AND s.branch_id=? AND s.status='PROGRAMADO' AND "+VALID_SHIFT+" AND (s.shift_date+s.start_time)<=t.starts AND "+SHIFT_END+">=t.ends";
        String sql="""
            WITH commitments AS (
              SELECT starts_at AS starts,starts_at+duration_minutes*INTERVAL '1 minute' AS ends FROM gym_classes
                WHERE trainer_account_id=? AND branch_id=? AND status='PROGRAMADA'
              UNION ALL
              SELECT starts_at_utc AT TIME ZONE 'UTC' AT TIME ZONE 'America/Lima',ends_at_utc AT TIME ZONE 'UTC' AT TIME ZONE 'America/Lima'
                FROM loyalty_benefit_appointments WHERE responsible_account_id=? AND branch_id=? AND status='SCHEDULED'
            )
            SELECT EXISTS(SELECT 1 FROM commitments t WHERE t.ends>?
            """+" AND EXISTS(SELECT 1 FROM staff_shifts s WHERE s.id=? AND "+coverage+")"
            +" AND NOT (? AND t.starts>=? AND t.ends<=?) AND NOT EXISTS(SELECT 1 FROM staff_shifts s WHERE s.id<>? AND "+coverage+"))";
        if(exists(sql,account,branch,account,branch,now,shift,account,branch,replace,newStart,newEnd,shift,account,branch))throw new ScheduleConflictException(ScheduleIssue.SHIFT_COVERAGE_REQUIRED);
    }
    private boolean exists(String sql,Object... args){return Boolean.TRUE.equals(jdbc.queryForObject(sql,Boolean.class,args));}
    private static Timestamp utc(LocalDateTime local){return Timestamp.valueOf(local.atZone(LIMA).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());}
}
