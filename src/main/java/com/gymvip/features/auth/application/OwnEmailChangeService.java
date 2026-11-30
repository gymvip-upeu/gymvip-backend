package com.gymvip.features.auth.application;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.features.communications.application.CommsServiceClient;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.security.StaffAccessPolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.security.SecureRandom;
import java.util.*;

@Service
public class OwnEmailChangeService {
    private final JdbcTemplate jdbc;
    private final AccountRepository accounts;
    private final SessionRepository sessions;
    private final PasswordEncoder passwords;
    private final CommsServiceClient comms;
    private final AuditService audit;
    private final TransactionTemplate transactions;
    public OwnEmailChangeService(JdbcTemplate jdbc,AccountRepository accounts,SessionRepository sessions,PasswordEncoder passwords,
                                CommsServiceClient comms,AuditService audit,TransactionTemplate transactions) {
        this.jdbc=jdbc;this.accounts=accounts;this.sessions=sessions;this.passwords=passwords;this.comms=comms;this.audit=audit;this.transactions=transactions;
    }
    public record Challenge(UUID challengeId,int expiresInMinutes) {}
    public Challenge start(String email,String target,String password) {
        Account actor=StaffAccessPolicy.actor(accounts,email);
        if(password==null || !passwords.matches(password,actor.getPasswordHash())) throw StaffAccessPolicy.denied();
        String destination=normalize(target);
        if(destination.equalsIgnoreCase(actor.getEmail())) throw new IllegalArgumentException("Introduce un correo distinto al actual.");
        String code=String.format(Locale.ROOT,"%06d",new SecureRandom().nextInt(1_000_000));
        UUID id=UUID.randomUUID();
        transactions.executeWithoutResult(status->{
            jdbc.queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",actor.getId());
            Integer recent=jdbc.queryForObject("SELECT COUNT(*) FROM account_email_changes WHERE account_id=? AND created_at>NOW()-INTERVAL '1 hour'",Integer.class,actor.getId());
            if(recent>=3) throw new com.gymvip.exception.TooManyRequestsException("Espera antes de solicitar otro cambio de correo.",3600);
            available(destination,actor.getId());
            jdbc.update("UPDATE account_email_changes SET code_hash=NULL WHERE account_id=? AND consumed_at IS NULL",actor.getId());
            jdbc.update("INSERT INTO account_email_changes(id,account_id,old_email,new_email,code_hash,expires_at) VALUES(?,?,?,?,?,NOW()+INTERVAL '10 minutes')",
                    id,actor.getId(),actor.getEmail(),destination,passwords.encode(code));
        });
        boolean sent=comms.sendAccountSecurityEmail(destination,"Confirma tu nuevo correo en GYM VIP","account_email_change",
                Map.of("code",code,"idempotencyKey",id.toString())).dispatched();
        if(!sent) {
            jdbc.update("UPDATE account_email_changes SET code_hash=NULL WHERE id=?",id);
            throw new ConflictException("No pudimos enviar el código. Conservamos tu correo actual; inténtalo más tarde.");
        }
        jdbc.update("UPDATE account_email_changes SET dispatched=TRUE WHERE id=? AND code_hash IS NOT NULL",id);
        return new Challenge(id,10);
    }
    public void confirm(String email,UUID id,String code) {
        Account actor=StaffAccessPolicy.actor(accounts,email);
        Boolean changed=transactions.execute(status->{
            jdbc.queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",actor.getId());
            var rows=jdbc.queryForList("""
                SELECT old_email,new_email,code_hash FROM account_email_changes
                WHERE id=? AND account_id=? AND dispatched AND consumed_at IS NULL AND code_hash IS NOT NULL
                  AND expires_at>NOW() AND attempts<5 FOR UPDATE
                """,id,actor.getId());
            if(rows.isEmpty()) return false;
            var row=rows.getFirst();
            if(code==null || !code.matches("[0-9]{6}") || !passwords.matches(code,(String)row.get("code_hash"))) {
                jdbc.update("UPDATE account_email_changes SET attempts=attempts+1,code_hash=CASE WHEN attempts>=4 THEN NULL ELSE code_hash END WHERE id=?",id);
                return false;
            }
            String destination=(String)row.get("new_email");
            jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?,528100))",Integer.class,destination);
            available(destination,actor.getId());
            if(jdbc.update("UPDATE accounts SET email=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND LOWER(email)=LOWER(?)",destination,actor.getId(),row.get("old_email"))!=1) return false;
            jdbc.update("UPDATE clients SET email=?,email_verified=TRUE WHERE account_id=?",destination,actor.getId());
            jdbc.update("UPDATE member_identities SET email_verified_at=NOW() WHERE account_id=?",actor.getId());
            jdbc.update("UPDATE account_email_changes SET consumed_at=NOW(),code_hash=NULL WHERE account_id=? AND consumed_at IS NULL",actor.getId());
            jdbc.update("UPDATE password_reset_tokens SET used_at=CURRENT_TIMESTAMP WHERE account_id=? AND used_at IS NULL",actor.getId());
            jdbc.update("UPDATE member_access_invitations SET revoked_at=NOW() WHERE account_id=? AND consumed_at IS NULL AND revoked_at IS NULL",actor.getId());
            sessions.deactivateMemberDevices(actor.getId());
            sessions.deleteByAccountId(actor.getId());
            audit.recordEvent(email,"CHANGE_VERIFIED_EMAIL","Account",actor.getId().toString(),"Nuevo correo verificado; sesiones revocadas");
            return true;
        });
        if(!Boolean.TRUE.equals(changed)) throw new IllegalArgumentException("El código es incorrecto, ya fue utilizado o venció.");
        comms.sendAccountSecurityEmail(email,"Se actualizó tu correo de acceso a GYM VIP","account_email_changed",Map.of("idempotencyKey","email-changed-"+id));
    }
    @org.springframework.scheduling.annotation.Scheduled(cron="0 35 * * * *")
    public void purgeExpired() { jdbc.update("DELETE FROM account_email_changes WHERE created_at<NOW()-INTERVAL '24 hours'"); }
    private void available(String email,UUID owner) {
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM accounts WHERE LOWER(email)=? AND id<>?
              UNION ALL SELECT 1 FROM clients WHERE LOWER(email)=? AND (account_id IS NULL OR account_id<>?))
            """,Boolean.class,email,owner,email,owner))) throw new ConflictException("No se puede utilizar ese correo. Elige otro o solicita ayuda.");
    }
    public static String normalize(String value) {
        String email=value==null?"":value.strip().toLowerCase(Locale.ROOT);
        if(email.length()>150 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") || email.contains("\r") || email.contains("\n"))
            throw new IllegalArgumentException("Introduce un correo válido de hasta 150 caracteres.");
        return email;
    }
}
