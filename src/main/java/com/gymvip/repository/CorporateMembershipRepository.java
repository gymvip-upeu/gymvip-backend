package com.gymvip.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;

@Repository
public class CorporateMembershipRepository {
    public record Contract(UUID membershipId,UUID requestId,String code,UUID organizationId,UUID branchId,String sponsorRuc,String sponsorName,long revision) {}
    public record Nominee(UUID clientId,String name,String code,boolean active) {}
    private final JdbcTemplate jdbc;
    public CorporateMembershipRepository(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public UUID membership(UUID period){return jdbc.queryForObject("SELECT membership_id FROM membership_periods WHERE id=?",UUID.class,period);}
    private List<Contract> query(String suffix,Object... parameters){
        return jdbc.query("SELECT membership_id,request_id,code,organization_id,branch_id,sponsor_ruc,sponsor_name,revision FROM membership_corporate_contracts "+suffix,
            (r,n)->new Contract(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getObject(4,UUID.class),r.getObject(5,UUID.class),r.getString(6),r.getString(7),r.getLong(8)),parameters);
    }
    public Optional<Contract> contract(UUID membership,boolean lock){return query("WHERE membership_id=?"+(lock?" FOR UPDATE":""),membership).stream().findFirst();}
    public Optional<Contract> request(UUID request){return query("WHERE request_id=?",request).stream().findFirst();}
    public void create(UUID membership,UUID request,String code,UUID organization,UUID branch,String ruc,String name,UUID actor){
        jdbc.update("INSERT INTO membership_corporate_contracts(membership_id,request_id,code,organization_id,branch_id,sponsor_ruc,sponsor_name,created_by) VALUES (?,?,?,?,?,?,?,?)",membership,request,code,organization,branch,ruc,name,actor);
    }
    public List<Nominee> nominees(UUID period){
        return jdbc.query("SELECT n.client_id,c.first_name||' '||c.last_name,c.member_code,n.revoked_at IS NULL FROM membership_corporate_beneficiaries n JOIN clients c ON c.id=n.client_id WHERE n.period_id=? ORDER BY n.assigned_at,n.client_id",
            (r,n)->new Nominee(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getBoolean(4)),period);
    }
    public boolean overlapping(UUID client,UUID exceptPeriod,java.time.LocalDate start,java.time.LocalDate end){
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM membership_access_periods WHERE client_id=? AND period_id<>? AND eligible AND start_date<? AND end_date>?)",Boolean.class,client,exceptPeriod,end,start));
    }
    public void nominate(UUID period,UUID client,UUID actor){
        jdbc.update("""
            INSERT INTO membership_corporate_beneficiaries(period_id,client_id,consent_confirmed,assigned_by) VALUES (?,?,TRUE,?)
            ON CONFLICT(period_id,client_id) DO UPDATE SET revoked_at=NULL,revoked_by=NULL,consent_confirmed=TRUE,assigned_by=EXCLUDED.assigned_by,assigned_at=NOW()
            """,period,client,actor);
    }
    public boolean revoke(UUID period,UUID client,UUID actor){
        return jdbc.update("UPDATE membership_corporate_beneficiaries SET revoked_at=NOW(),revoked_by=? WHERE period_id=? AND client_id=? AND revoked_at IS NULL",actor,period,client)==1;
    }
    public void advance(UUID membership){jdbc.update("UPDATE membership_corporate_contracts SET revision=revision+1 WHERE membership_id=?",membership);}
}
