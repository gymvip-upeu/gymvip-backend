package com.gymvip.service;

import com.gymvip.security.TenantScopeResolver;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class StaffScheduleDeviceService {
    public record Device(@NotBlank @Size(max=500) String token,@NotBlank @Pattern(regexp="ANDROID") String platform,boolean consent){}
    private final JdbcTemplate jdbc;private final TenantScopeResolver tenants;private final ScheduleChangeNoticeService notices;
    public StaffScheduleDeviceService(JdbcTemplate jdbc,TenantScopeResolver tenants,ScheduleChangeNoticeService notices){this.jdbc=jdbc;this.tenants=tenants;this.notices=notices;}
    private UUID ownSession(String email,String session){
        var actor=tenants.resolveActorByEmail(email);
        if(session==null||!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM sessions WHERE account_id=? AND token=? AND expires_at>CURRENT_TIMESTAMP)",Boolean.class,actor.getId(),session)))throw new AccessDeniedException("La sesión del dispositivo cambió o venció.");return actor.getId();
    }
    @Transactional
    public Map<String,Boolean> register(String email,String session,Device device){
        UUID account=ownSession(email,session);
        if(!account.equals(notices.requireStaffAccount(email))||!device.consent())throw new AccessDeniedException("Activa las alertas de horario para registrar este dispositivo.");
        String token=device.token().trim();if(token.isEmpty())throw new IllegalArgumentException("Dispositivo no válido.");
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",token);
        jdbc.update("UPDATE account_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE device_token=? AND account_id<>?",token,account);
        jdbc.update("""
            INSERT INTO account_device_tokens(account_id,device_token,platform,session_token,is_active)
            VALUES (?,?,'ANDROID',?,true) ON CONFLICT(account_id,device_token)
            DO UPDATE SET session_token=EXCLUDED.session_token,is_active=true,updated_at_utc=CURRENT_TIMESTAMP
            """,account,token,session);
        return Map.of("registered",true);
    }
    @Transactional
    public Map<String,Boolean> unregister(String email,String session,Device device){
        UUID account=ownSession(email,session);
        jdbc.update("UPDATE account_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE account_id=? AND device_token=? AND session_token=?",account,device.token().trim(),session);
        return Map.of("unregistered",true);
    }
}
