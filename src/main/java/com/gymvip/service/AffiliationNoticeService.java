package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

/** Same durable B2B requests for web and mobile. No gym operational audience. */
@Service
public class AffiliationNoticeService {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private static final String EVENT = "CONCAT('affiliation:',r.id,':',(EXTRACT(EPOCH FROM COALESCE(r.updated_at_utc,r.created_at_utc))*1000000)::bigint)";
    public AffiliationNoticeService(JdbcTemplate jdbc,TenantScopeResolver scope){this.jdbc=jdbc;this.scope=scope;}

    static String eventId(UUID request,Instant at){
        long micros=Math.addExact(Math.multiplyExact(at.getEpochSecond(),1_000_000L),at.getNano()/1_000L);
        return "affiliation:"+request+":"+micros;
    }
    private Account administrator(String email){
        Account actor=scope.resolveActorByEmail(email);
        if(!StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN"))return null;
        if(!"ACTIVO".equals(actor.getStatus())||actor.isMustChangePassword())throw StaffAccessPolicy.denied();
        return actor;
    }
    @Transactional(readOnly=true)
    public List<MemberWorkspaceService.MemberInboxItem> list(String email,boolean archived){
        Account actor=administrator(email);if(actor==null)return List.of();
        return jdbc.query("SELECT "+EVENT+" AS item_id,r.business_name,r.status,COALESCE(r.updated_at_utc,r.created_at_utc) AS activity,"
                +" EXISTS(SELECT 1 FROM staff_inbox_reads x WHERE x.account_id=? AND x.item_id="+EVENT+") AS is_read"
                +" FROM organization_requests r WHERE EXISTS(SELECT 1 FROM inbox_archives x WHERE x.account_id=? AND x.item_id="+EVENT+")=?"
                +" ORDER BY activity DESC,r.id LIMIT 100",(r,n)->new MemberWorkspaceService.MemberInboxItem(
                    r.getString("item_id"),actor.getId().toString(),"Solicitud de afiliación",
                    r.getString("business_name")+" · "+r.getString("status"),"AFILIACION_EMPRESA",
                    r.getTimestamp("activity").toInstant().toString(),r.getBoolean("is_read"),archived,true),
                actor.getId(),actor.getId(),archived);
    }
    @Transactional(readOnly=true)
    public long unreadCount(String email){
        Account actor=administrator(email);if(actor==null)return 0;
        Long count=jdbc.queryForObject("SELECT COUNT(*) FROM organization_requests r WHERE NOT EXISTS"
                +"(SELECT 1 FROM staff_inbox_reads x WHERE x.account_id=? AND x.item_id="+EVENT+") AND NOT EXISTS"
                +"(SELECT 1 FROM inbox_archives x WHERE x.account_id=? AND x.item_id="+EVENT+")",Long.class,actor.getId(),actor.getId());
        return count==null?0:count;
    }
    private Account requireVisible(String email,String item){
        Account actor=administrator(email);
        if(actor==null||!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM organization_requests r WHERE "+EVENT+"=?)",Boolean.class,item)))
            throw new ResourceNotFoundException("Aviso de afiliación no encontrado.");
        return actor;
    }
    @Transactional
    public Map<String,Object> markRead(String email,String item){
        Account actor=requireVisible(email,item);
        jdbc.update("INSERT INTO staff_inbox_reads(id,account_id,item_id) VALUES (?,?,?) ON CONFLICT(account_id,item_id) DO NOTHING",UUID.randomUUID(),actor.getId(),item);
        return Map.of("itemId",item,"read",true);
    }
    @Transactional
    public void archive(String email,String item){
        Account actor=requireVisible(email,item);
        jdbc.update("INSERT INTO inbox_archives(account_id,item_id) VALUES (?,?) ON CONFLICT DO NOTHING",actor.getId(),item);
    }
}
