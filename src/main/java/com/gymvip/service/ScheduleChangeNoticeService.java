package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

/** Own staff schedule events only. Same live predicate for list/count/read/archive. */
@Service
@Transactional
public class ScheduleChangeNoticeService {
    private final JdbcTemplate jdbc;private final TenantScopeResolver tenants;
    public ScheduleChangeNoticeService(JdbcTemplate jdbc,TenantScopeResolver tenants){this.jdbc=jdbc;this.tenants=tenants;}
    private record View(Account actor,UUID org,UUID branch,boolean classes){}
    private View view(String email){
        var a=tenants.resolveActorByEmail(email);var roles=a.getRoles().stream().map(PermissionCatalog::canonicalRole).toList();
        if(!"ACTIVO".equals(a.getStatus())||a.isMustChangePassword()||a.isDirectoryOnly()||a.getPrimaryBranchId()==null||roles.stream().anyMatch(r->Set.of("SUPER_ADMIN","SOPORTE_PLATAFORMA","CLIENTE").contains(r))||a.getRoles().stream().noneMatch(PermissionCatalog::isStaffRole))return null;
        try{var s=tenants.operationalScopeForActor(a,null,a.getPrimaryBranchId());return new View(a,s.organizationId(),s.branchId(),PermissionCatalog.hasPermission(a.getRoles(),"training.classes.notifications"));}catch(org.springframework.security.access.AccessDeniedException|IllegalArgumentException ignored){return null;}
    }
    private static final String FROM=" FROM schedule_change_events n JOIN branches b ON b.id=n.branch_id LEFT JOIN schedule_change_notice_reads x ON x.event_id=n.id AND x.account_id=? WHERE n.target_account_id=? AND n.organization_id=? AND n.branch_id=? AND b.status='ACTIVO' AND (? OR n.resource_kind='SHIFT') ";
    private static final String ARCHIVED="(x.archived_at_utc IS NOT NULL OR (x.read_at_utc IS NOT NULL AND n.recorded_at_utc<(CURRENT_TIMESTAMP AT TIME ZONE 'UTC')-INTERVAL '30 days'))";
    private Object[] args(View v,Object... rest){var args=new ArrayList<Object>(List.of(v.actor().getId(),v.actor().getId(),v.org(),v.branch(),v.classes()));Collections.addAll(args,rest);return args.toArray();}
    @Transactional(readOnly=true)
    public List<MemberWorkspaceService.MemberInboxItem> list(String email,boolean archived){
        var v=view(email);if(v==null)return List.of();return jdbc.query("SELECT n.*,x.read_at_utc IS NOT NULL AS is_read"+FROM+" AND "+ARCHIVED+"=? ORDER BY (x.read_at_utc IS NULL) DESC,n.recorded_at_utc DESC,n.id LIMIT 100",(r,i)->new MemberWorkspaceService.MemberInboxItem("schedule:"+r.getObject("id"),v.actor().getId().toString(),r.getString("notice_title"),r.getString("notice_message"),"HORARIO",r.getObject("recorded_at_utc",LocalDateTime.class).toInstant(ZoneOffset.UTC).toString(),r.getBoolean("is_read"),archived,r.getBoolean("is_read")),args(v,archived));
    }
    @Transactional(readOnly=true)
    public long unreadCount(String email){var v=view(email);if(v==null)return 0;Long count=jdbc.queryForObject("SELECT COUNT(*)"+FROM+" AND x.read_at_utc IS NULL AND NOT "+ARCHIVED,Long.class,args(v));return count==null?0:count;}
    MemberWorkspaceService.MemberInboxItem exactNotice(String email,String item){
        var own=visible(email,item);
        return jdbc.query("SELECT n.*,x.read_at_utc IS NOT NULL AS is_read,"+ARCHIVED+" AS is_archived"+FROM+" AND n.id=?",(r,i)->new MemberWorkspaceService.MemberInboxItem(item,own.view().actor().getId().toString(),r.getString("notice_title"),r.getString("notice_message"),"HORARIO",r.getObject("recorded_at_utc",LocalDateTime.class).toInstant(ZoneOffset.UTC).toString(),r.getBoolean("is_read"),r.getBoolean("is_archived"),r.getBoolean("is_read")),args(own.view(),own.id())).stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Aviso de horario no disponible."));
    }
    private record Visible(View view,UUID id){}
    UUID requireStaffAccount(String email){
        var v=view(email);if(v==null)throw new org.springframework.security.access.AccessDeniedException("Tu cuenta no tiene avisos de horario de una sede asignada.");return v.actor().getId();
    }
    boolean pushUnread(String email,String item){
        var v=view(email);if(v==null)return false;UUID id;
        try{id=UUID.fromString(item.substring("schedule:".length()));}catch(RuntimeException bad){return false;}
        return !jdbc.queryForList("SELECT n.id"+FROM+" AND n.id=? AND x.read_at_utc IS NULL AND NOT "+ARCHIVED+" AND n.recorded_at_utc>=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC')-INTERVAL '24 hours'",args(v,id)).isEmpty();
    }
    record AuthorizedEvent(UUID account,UUID organization,UUID branch,String kind,UUID resource,int revision,String action,String before,String after,LocalDateTime changedAt){}
    AuthorizedEvent authorizedEvent(String email,String item){
        var visible=visible(email,item);
        return jdbc.query("SELECT n.*"+FROM+" AND n.id=?",(r,i)->new AuthorizedEvent(visible.view().actor().getId(),r.getObject("organization_id",UUID.class),r.getObject("branch_id",UUID.class),r.getString("resource_kind"),r.getObject("resource_id",UUID.class),r.getInt("revision"),r.getString("action"),r.getString("before_snapshot"),r.getString("after_snapshot"),r.getObject("recorded_at_utc",LocalDateTime.class)),args(visible.view(),visible.id())).stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Aviso de horario no disponible."));
    }
    private Visible visible(String email,String item){
        UUID id;try{id=UUID.fromString(item.substring("schedule:".length()));}catch(RuntimeException invalid){throw new ResourceNotFoundException("Aviso de horario no disponible.");}
        var v=view(email);if(v==null||jdbc.queryForList("SELECT n.id"+FROM+" AND n.id=?",args(v,id)).isEmpty())throw new ResourceNotFoundException("Aviso de horario no disponible.");return new Visible(v,id);
    }
    public Map<String,Object> markRead(String email,String item){var v=visible(email,item);jdbc.update("INSERT INTO schedule_change_notice_reads(event_id,account_id) VALUES (?,?) ON CONFLICT DO NOTHING",v.id(),v.view().actor().getId());return Map.of("itemId",item,"read",true);}
    public void archive(String email,String item){var v=visible(email,item);if(jdbc.update("UPDATE schedule_change_notice_reads SET archived_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE event_id=? AND account_id=?",v.id(),v.view().actor().getId())!=1)throw new IllegalArgumentException("Lee el aviso antes de archivarlo.");}
}
