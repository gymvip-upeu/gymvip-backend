package com.gymvip.repository;

import com.gymvip.util.CoveragePolicy.Period;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.time.LocalDate;
import java.util.*;

@Repository
public class CoverageRepository {
    public record ClientRow(UUID id,String code,String name,String document,String status,String contractStatus) {}
    public record PaidRow(UUID clientId,Period period) {}
    private final JdbcTemplate jdbc;
    public CoverageRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public List<ClientRow> clients(UUID id,String query) { return clients(id,query,null); }
    public List<ClientRow> clients(UUID id,String query,com.gymvip.security.TenantScopeResolver.OperationalScope scope) {
        return jdbc.query("""
            SELECT c.id,c.member_code,c.first_name||' '||c.last_name AS name,c.status,
              CASE WHEN EXISTS(SELECT 1 FROM membership_access_periods f WHERE f.client_id=c.id AND f.beneficiary)
                THEN 'VIGENTE' ELSE m.status END AS contract_status,
              (SELECT d.document_type||' '||d.document_number FROM documents d WHERE d.client_id=c.id AND d.is_primary ORDER BY d.id LIMIT 1) AS document
            FROM clients c LEFT JOIN memberships m ON m.client_id=c.id AND m.service_code='GYM'
            WHERE (?::uuid IS NULL OR c.id=?::uuid) AND
              (?='' OR position(lower(?) in lower(c.first_name||' '||c.last_name||' '||coalesce(c.member_code,'')))>0
                OR EXISTS (SELECT 1 FROM documents d WHERE d.client_id=c.id AND position(lower(?) in lower(d.document_number))>0))
              AND (?::uuid IS NULL OR EXISTS (SELECT 1 FROM branches b WHERE b.id=c.branch_id AND b.organization_id=? AND (?::uuid IS NULL OR b.id=?)))
            ORDER BY c.last_name,c.first_name,c.id
            """,(r,n)->new ClientRow(r.getObject("id",UUID.class),r.getString("member_code"),r.getString("name"),
                r.getString("document"),r.getString("status"),r.getString("contract_status")),id,id,query,query,query,scope==null?null:scope.organizationId(),scope==null?null:scope.organizationId(),scope==null?null:scope.branchId(),scope==null?null:scope.branchId());
    }
    public List<PaidRow> paid(UUID id) { return paid(id,null); }
    public List<PaidRow> paid(UUID id, com.gymvip.security.TenantScopeResolver.OperationalScope scope) {
        return jdbc.query("""
            SELECT p.client_id,p.plan_id,p.plan_name AS name,p.start_date,p.end_date
            FROM membership_access_periods p
            WHERE p.eligible AND (p.access_mode<>'SESSIONS' OR p.remaining_sessions>0)
              AND (?::uuid IS NULL OR p.client_id=?::uuid)
              AND (?::uuid IS NULL OR EXISTS (SELECT 1 FROM clients c JOIN branches b ON c.branch_id=b.id WHERE c.id=p.client_id AND b.organization_id=? AND (?::uuid IS NULL OR b.id=?)))
            ORDER BY p.start_date,p.end_date,p.period_id
            """,(r,n)->new PaidRow(r.getObject("client_id",UUID.class),new Period(r.getObject("plan_id",UUID.class),
                r.getString("name"),r.getObject("start_date",LocalDate.class),r.getObject("end_date",LocalDate.class))),id,id,scope==null?null:scope.organizationId(),scope==null?null:scope.organizationId(),scope==null?null:scope.branchId(),scope==null?null:scope.branchId());
    }

    public void lockAttendanceClient(UUID clientId) {
        if (jdbc.query("SELECT id FROM clients WHERE id=? FOR UPDATE",(r,n)->r.getObject(1,UUID.class),clientId).isEmpty()) {
            throw new com.gymvip.exception.ClientNotFoundException("Socio no encontrado.");
        }
    }

    public void consumeAttendance(UUID clientId,UUID attendanceId,LocalDate day) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM membership_session_usage WHERE attendance_id=?)",Boolean.class,attendanceId))) return;
        boolean unlimited = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM membership_access_periods WHERE client_id=? AND eligible
                    AND access_mode<>'SESSIONS' AND start_date<=? AND end_date>?)
                """,Boolean.class,clientId,day,day));
        if (unlimited) return;
        var periods=jdbc.query("""
                SELECT b.period_id FROM membership_session_balances b JOIN membership_periods p ON p.id=b.period_id
                WHERE b.used_sessions<b.total_sessions AND EXISTS(SELECT 1 FROM membership_access_periods a
                    WHERE a.period_id=b.period_id AND a.client_id=? AND a.eligible AND a.access_mode='SESSIONS'
                      AND a.start_date<=? AND a.end_date>?)
                ORDER BY p.end_date,p.start_date,b.period_id LIMIT 1 FOR UPDATE OF b
                """,(r,n)->r.getObject(1,UUID.class),clientId,day,day);
        if (periods.isEmpty()) throw new com.gymvip.exception.ConflictException("No hay sesiones disponibles ni cobertura válida para registrar la asistencia.");
        UUID period=periods.getFirst();
        if (jdbc.update("UPDATE membership_session_balances SET used_sessions=used_sessions+1 WHERE period_id=? AND used_sessions<total_sessions",period)!=1) {
            throw new com.gymvip.exception.ConflictException("El paquete de sesiones se agotó. Consulta su saldo.");
        }
        jdbc.update("INSERT INTO membership_session_usage(attendance_id,period_id,client_id,attendance_date) VALUES(?,?,?,?)",attendanceId,period,clientId,day);
    }
    public boolean recordedSessionStillValid(UUID clientId,LocalDate day) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM membership_session_usage u JOIN membership_access_periods a ON a.period_id=u.period_id
                    AND a.client_id=u.client_id WHERE u.client_id=? AND u.attendance_date=? AND a.eligible
                    AND a.access_mode='SESSIONS' AND a.start_date<=? AND a.end_date>?)
                """,Boolean.class,clientId,day,day,day));
    }
}
