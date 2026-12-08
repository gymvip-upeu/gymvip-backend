package com.gymvip.repository;

import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.model.PlanAccessTerms;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@Repository
public class MembershipAccessRepository {
    public record Client(UUID id,UUID organizationId,UUID branchId,String name,String code,String status) { }
    public record Candidate(UUID id,String name,String code) { }
    public record Student(UUID id,UUID requestId,UUID clientId,String institution,String evidenceReference,LocalDate validFrom,
                          LocalDate validUntil,Instant verifiedAt,Instant revokedAt) { }
    public record FamilyMember(UUID periodId,UUID clientId,String name,String code,String relationship,boolean active) { }
    public record Period(UUID id,UUID holderClientId,String planName,PlanAccessTerms accessTerms,LocalDate startDate,
                         LocalDate endExclusive,boolean paid,boolean cancelled,long familyRevision,Integer usedSessions,Integer remainingSessions,boolean beneficiary) { }
    private final JdbcTemplate jdbc;
    public MembershipAccessRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public Client client(UUID id) {
        return jdbc.query("""
                SELECT c.id,b.organization_id,c.branch_id,c.first_name||' '||c.last_name,c.member_code,c.status
                FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=?
                """,(r,n)->new Client(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getString(4),r.getString(5),r.getString(6)),id)
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Socio no encontrado o sin sede asignada para esta modalidad."));
    }

    public void lockClients(UUID... ids) {
        Arrays.stream(ids).distinct().sorted().forEach(id -> jdbc.query("SELECT id FROM clients WHERE id=? FOR UPDATE",(r,n)->r.getObject(1,UUID.class),id));
    }
    public List<Candidate> familyCandidates(UUID holder,UUID branch,String query) {
        return jdbc.query("""
                SELECT id,first_name||' '||last_name,member_code FROM clients WHERE branch_id=? AND status='ACTIVO' AND id<>?
                  AND (POSITION(LOWER(?) IN LOWER(first_name||' '||last_name))>0 OR POSITION(LOWER(?) IN LOWER(COALESCE(member_code,'')))>0)
                ORDER BY last_name,first_name,id LIMIT 20
                """,(r,n)->new Candidate(r.getObject(1,UUID.class),r.getString(2),r.getString(3)),branch,holder,query,query);
    }

    public Optional<Student> currentStudent(UUID client) {
        return jdbc.query("SELECT * FROM student_verifications WHERE client_id=? AND revoked_at IS NULL",this::student,client).stream().findFirst();
    }
    public Optional<Student> studentRequest(UUID requestId) {
        return jdbc.query("SELECT * FROM student_verifications WHERE request_id=?",this::student,requestId).stream().findFirst();
    }
    public Student recordStudent(UUID client,UUID requestId,String institution,String reference,LocalDate from,LocalDate until,UUID actor) {
        UUID id=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO student_verifications(id,request_id,client_id,institution,evidence_reference,valid_from,valid_until,verified_by)
                VALUES(?,?,?,?,?,?,?,?)
                """,id,requestId,client,institution,reference,from,until,actor);
        return currentStudent(client).orElseThrow();
    }
    public boolean revokeStudent(UUID client,UUID id,UUID actor,String reason) {
        return jdbc.update("UPDATE student_verifications SET revoked_at=NOW(),revoked_by=?,revocation_reason=? WHERE id=? AND client_id=? AND revoked_at IS NULL",actor,reason,id,client)==1;
    }
    public boolean studentPeriodWouldLoseCoverage(UUID client,LocalDate today,LocalDate from,LocalDate until) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM membership_access_periods WHERE client_id=? AND NOT beneficiary
                    AND access_mode='STUDENT' AND end_date>? AND (start_date<? OR end_date-1>?))
                """,Boolean.class,client,today,from,until));
    }
    private Student student(ResultSet r,int row) throws SQLException {
        return new Student(r.getObject("id",UUID.class),r.getObject("request_id",UUID.class),r.getObject("client_id",UUID.class),
                r.getString("institution"),r.getString("evidence_reference"),r.getObject("valid_from",LocalDate.class),r.getObject("valid_until",LocalDate.class),
                r.getTimestamp("verified_at").toInstant(),r.getTimestamp("revoked_at")==null?null:r.getTimestamp("revoked_at").toInstant());
    }

    private static final String PERIOD_QUERY="""
            SELECT p.id,m.client_id,v.name,v.access_mode,v.max_members,v.included_sessions,p.start_date,p.end_date,
                EXISTS(SELECT 1 FROM membership_access_periods a WHERE a.period_id=p.id AND NOT a.beneficiary) AS paid,
                p.cancelled_at_utc IS NOT NULL OR m.status='CANCELADA' AS cancelled,p.family_revision,
                sb.used_sessions,CASE WHEN sb.period_id IS NOT NULL THEN sb.total_sessions-sb.used_sessions END AS remaining_sessions,
                FALSE AS beneficiary
            FROM membership_periods p JOIN memberships m ON m.id=p.membership_id JOIN plan_versions v ON v.id=p.plan_version_id
            LEFT JOIN membership_session_balances sb ON sb.period_id=p.id
            """;

    public Period period(UUID holder,UUID period,boolean lock) {
        return jdbc.query(PERIOD_QUERY+" WHERE p.id=? AND m.client_id=?"+(lock?" FOR UPDATE OF p":""),this::period,period,holder)
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Período no encontrado para este titular."));
    }
    public List<Period> periods(UUID client) {
        return jdbc.query(PERIOD_QUERY+" WHERE m.client_id=? ORDER BY p.start_date DESC,p.id LIMIT 30",this::period,client);
    }
    private Period period(ResultSet r,int row) throws SQLException {
        return new Period(r.getObject("id",UUID.class),r.getObject("client_id",UUID.class),r.getString("name"),
                new PlanAccessTerms(PlanAccessTerms.Mode.valueOf(r.getString("access_mode")),r.getInt("max_members"),r.getObject("included_sessions",Integer.class)),
                r.getObject("start_date",LocalDate.class),r.getObject("end_date",LocalDate.class),r.getBoolean("paid"),r.getBoolean("cancelled"),
                r.getLong("family_revision"),r.getObject("used_sessions",Integer.class),r.getObject("remaining_sessions",Integer.class),r.getBoolean("beneficiary"));
    }

    public List<Period> beneficiaryPeriods(UUID client) {
        return jdbc.query("""
                SELECT period_id AS id,holder_client_id AS client_id,plan_name AS name,access_mode,max_members,included_sessions,
                    start_date,end_date,TRUE AS paid,FALSE AS cancelled,family_revision,NULL::INTEGER AS used_sessions,
                    NULL::INTEGER AS remaining_sessions,TRUE AS beneficiary
                FROM membership_access_periods WHERE client_id=? AND beneficiary ORDER BY start_date DESC,period_id LIMIT 30
                """,this::period,client);
    }
    public List<FamilyMember> family(UUID holder) {
        return jdbc.query("""
                SELECT f.period_id,f.client_id,c.first_name||' '||c.last_name,c.member_code,f.relationship,f.revoked_at IS NULL
                FROM membership_family_members f JOIN clients c ON c.id=f.client_id
                WHERE f.period_id IN (SELECT p.id FROM membership_periods p JOIN memberships m ON m.id=p.membership_id
                    WHERE m.client_id=? ORDER BY p.start_date DESC,p.id LIMIT 30)
                ORDER BY f.assigned_at,f.client_id
                """,(r,n)->new FamilyMember(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4),r.getString(5),r.getBoolean(6)),holder);
    }
    public List<FamilyMember> familyPeriod(UUID holder,UUID period) {
        return jdbc.query("""
                SELECT f.period_id,f.client_id,c.first_name||' '||c.last_name,c.member_code,f.relationship,f.revoked_at IS NULL
                FROM membership_family_members f JOIN clients c ON c.id=f.client_id
                JOIN membership_periods p ON p.id=f.period_id JOIN memberships m ON m.id=p.membership_id
                WHERE m.client_id=? AND p.id=? ORDER BY f.assigned_at,f.client_id
                """,(r,n)->new FamilyMember(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4),r.getString(5),r.getBoolean(6)),holder,period);
    }
    public boolean hasOverlappingAccess(UUID client,UUID exceptPeriod,LocalDate start,LocalDate end) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM membership_access_periods WHERE client_id=? AND period_id<>?
                    AND start_date<? AND end_date>?)
                """,Boolean.class,client,exceptPeriod,end,start));
    }
    public void addFamily(UUID period,UUID client,String relationship,UUID actor) {
        jdbc.update("""
                INSERT INTO membership_family_members(period_id,client_id,relationship,consent_confirmed,assigned_by)
                VALUES(?,?,?,TRUE,?) ON CONFLICT(period_id,client_id) DO UPDATE SET revoked_at=NULL,revoked_by=NULL,
                    relationship=EXCLUDED.relationship,assigned_by=EXCLUDED.assigned_by,assigned_at=NOW()
                """,period,client,relationship,actor);
        jdbc.update("UPDATE membership_periods SET family_revision=family_revision+1 WHERE id=?",period);
    }
    public boolean revokeFamily(UUID period,UUID client,UUID actor) {
        int affected=jdbc.update("UPDATE membership_family_members SET revoked_at=NOW(),revoked_by=? WHERE period_id=? AND client_id=? AND revoked_at IS NULL",actor,period,client);
        if (affected==1) jdbc.update("UPDATE membership_periods SET family_revision=family_revision+1 WHERE id=?",period);
        return affected==1;
    }
}
