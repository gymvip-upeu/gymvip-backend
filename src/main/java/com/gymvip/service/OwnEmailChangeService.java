package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.TooManyRequestsException;
import com.gymvip.integration.CommsServiceClient;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.security.StaffAccessPolicy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.security.SecureRandom;
import java.util.*;

@Service
public class OwnEmailChangeService {
    private static final int LIFETIME_MINUTES = 10;
    private static final SecureRandom RANDOM = new SecureRandom();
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

    public enum Problem {
        SAME_ADDRESS("Introduce un correo distinto al actual."),
        INVALID_EMAIL("Introduce un correo válido de hasta 150 caracteres."),
        INVALID_PASSWORD("La contraseña actual es incorrecta."),
        DESTINATION_UNAVAILABLE("No se puede utilizar ese correo. Elige otro o solicita ayuda."),
        IN_PROGRESS("Ya hay una solicitud de cambio en curso. Espera a que venza antes de iniciar otra."),
        DELIVERY_UNAVAILABLE("No pudimos enviar el código. Conservamos tu correo actual. Inténtalo más tarde."),
        DELIVERY_UNKNOWN("Aún no pudimos confirmar el envío. Si recibes el código, puedes ingresarlo."),
        INVALID_CODE("El código es incorrecto, ya fue utilizado o venció.");

        private final String message;
        Problem(String message) { this.message = message; }
    }

    public static final class Failure extends IllegalArgumentException {
        private final Problem problem;
        private final Integer retryAfterSeconds;
        private final Challenge pendingChallenge;

        Failure(Problem problem) { this(problem, null); }
        Failure(Problem problem, Integer retryAfterSeconds) { this(problem, retryAfterSeconds, null); }
        Failure(Problem problem, Integer retryAfterSeconds, Challenge pendingChallenge) {
            super(problem.message);
            this.problem = problem;
            this.retryAfterSeconds = retryAfterSeconds;
            this.pendingChallenge = pendingChallenge;
        }
        public Problem problem() { return problem; }
        public Integer retryAfterSeconds() { return retryAfterSeconds; }
        public Challenge pendingChallenge() { return pendingChallenge; }
    }

    private record Reservation(Challenge challenge, String code, Failure failure) {
        @Override public String toString() { return "Reservation[datos privados omitidos]"; }
    }

    public Challenge start(String email,String target,String password) {
        Account actor = StaffAccessPolicy.actor(accounts, email);
        if (password == null || !passwords.matches(password, actor.getPasswordHash())) {
            throw new Failure(Problem.INVALID_PASSWORD);
        }
        String destination = normalize(target);
        if (destination.equalsIgnoreCase(actor.getEmail().strip())) throw new Failure(Problem.SAME_ADDRESS);

        Reservation reservation = transactions.execute(status -> reserve(actor, destination));
        if (reservation.failure() != null) throw reservation.failure();
        if (reservation.code() == null) return reservation.challenge();

        UUID id = reservation.challenge().challengeId();
        var result = comms.sendAccountSecurityEmail(destination, "Confirma tu nuevo correo en GYM VIP",
                "account_email_change", Map.of("code", reservation.code(), "idempotencyKey", id.toString()));
        if (result == null || result.outcomeUnknown()) {
            var protectedChallenge = jdbc.queryForList("""
                    UPDATE account_email_changes SET dispatch_outcome_unknown=TRUE
                    WHERE id=? AND NOT dispatched AND code_hash IS NOT NULL
                        AND consumed_at IS NULL AND expires_at>clock_timestamp()
                    RETURNING CAST(CEIL(EXTRACT(EPOCH FROM expires_at-clock_timestamp())) AS INTEGER) AS remaining_seconds
                    """, id);
            if (protectedChallenge.isEmpty()) throw new Failure(Problem.INVALID_CODE);
            throw pendingDelivery(id, ((Number) protectedChallenge.getFirst().get("remaining_seconds")).intValue());
        }
        if (!result.dispatched()) {
            jdbc.update("UPDATE account_email_changes SET code_hash=NULL WHERE id=?", id);
            throw new Failure(Problem.DELIVERY_UNAVAILABLE, 30);
        }
        if (jdbc.update("""
                UPDATE account_email_changes SET dispatched=TRUE
                WHERE id=? AND code_hash IS NOT NULL AND consumed_at IS NULL AND expires_at>clock_timestamp()
                """, id) != 1) {
            throw new Failure(Problem.INVALID_CODE);
        }
        return reservation.challenge();
    }

    private Reservation reserve(Account actor, String destination) {
        lockActor(actor);
        var pending = jdbc.queryForList("""
                SELECT id,new_email,dispatched,dispatch_outcome_unknown,
                  CAST(CEIL(EXTRACT(EPOCH FROM expires_at-clock_timestamp())) AS INTEGER) AS remaining_seconds
                FROM account_email_changes
                WHERE account_id=? AND consumed_at IS NULL AND code_hash IS NOT NULL
                  AND expires_at>clock_timestamp()
                ORDER BY created_at DESC LIMIT 1
                """, actor.getId());
        if (!pending.isEmpty()) {
            var row = pending.getFirst();
            int seconds = Math.max(1, ((Number) row.get("remaining_seconds")).intValue());
            if (Boolean.TRUE.equals(row.get("dispatched")) && destination.equals(row.get("new_email"))) {
                return new Reservation(new Challenge((UUID) row.get("id"), Math.ceilDiv(seconds, 60)), null, null);
            }
            if (Boolean.TRUE.equals(row.get("dispatch_outcome_unknown")) && destination.equals(row.get("new_email"))) {
                throw pendingDelivery((UUID) row.get("id"), seconds);
            }
            throw new Failure(Problem.IN_PROGRESS, seconds);
        }
        Integer recent = jdbc.queryForObject("""
                SELECT COUNT(*) FROM account_email_changes WHERE account_id=? AND created_at>NOW()-INTERVAL '1 hour'
                """, Integer.class, actor.getId());
        if (recent != null && recent >= 3) {
            throw new TooManyRequestsException("Espera antes de solicitar otro cambio de correo.", 3600);
        }
        Integer coolingDown = jdbc.queryForObject("""
                SELECT COUNT(*) FROM account_email_changes WHERE account_id=? AND consumed_at IS NULL
                AND code_hash IS NULL AND created_at>NOW()-INTERVAL '30 seconds'
                """, Integer.class, actor.getId());
        if (coolingDown != null && coolingDown > 0) {
            throw new TooManyRequestsException("Espera antes de solicitar otro cambio de correo.", 30);
        }
        UUID id = UUID.randomUUID();
        if (!available(destination, actor.getId())) {
            // Charge the limit without persisting anyone else's address.
            saveReservation(id, actor, actor.getEmail(), null);
            return new Reservation(null, null, new Failure(Problem.DESTINATION_UNAVAILABLE));
        }
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        saveReservation(id, actor, destination, passwords.encode(code));
        return new Reservation(new Challenge(id, LIFETIME_MINUTES), code, null);
    }

    private Failure pendingDelivery(UUID id, int remainingSeconds) {
        int seconds = Math.max(1, remainingSeconds);
        return new Failure(Problem.DELIVERY_UNKNOWN, seconds, new Challenge(id, Math.ceilDiv(seconds, 60)));
    }

    private void saveReservation(UUID id, Account actor, String destination, String hash) {
        jdbc.update("""
                INSERT INTO account_email_changes(id,account_id,old_email,new_email,code_hash,expires_at)
                VALUES(?,?,?,?,?,NOW()+INTERVAL '10 minutes')
                """, id, actor.getId(), actor.getEmail(), destination, hash);
    }

    private void lockActor(Account actor) {
        if (jdbc.queryForList("""
                SELECT id FROM accounts WHERE id=? AND email=? AND password_hash=?
                  AND UPPER(status)='ACTIVO' AND NOT must_change_password FOR UPDATE
                """, actor.getId(), actor.getEmail(), actor.getPasswordHash()).isEmpty()) {
            throw StaffAccessPolicy.denied();
        }
    }
    public void confirm(String email,UUID id,String code) {
        Account actor=StaffAccessPolicy.actor(accounts,email);
        Boolean changed=transactions.execute(status->{
            lockActor(actor);
            var rows=jdbc.queryForList("""
                SELECT old_email,new_email,code_hash FROM account_email_changes
                WHERE id=? AND account_id=? AND (dispatched OR dispatch_outcome_unknown)
                  AND consumed_at IS NULL AND code_hash IS NOT NULL
                  AND expires_at>clock_timestamp() AND attempts<5 FOR UPDATE
                """,id,actor.getId());
            if(rows.isEmpty()) return false;
            var row=rows.getFirst();
            if(code==null || !code.matches("[0-9]{6}") || !passwords.matches(code,(String)row.get("code_hash"))) {
                jdbc.update("UPDATE account_email_changes SET attempts=attempts+1,code_hash=CASE WHEN attempts>=4 THEN NULL ELSE code_hash END WHERE id=?",id);
                return false;
            }
            String destination=(String)row.get("new_email");
            jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?,528100))",Integer.class,destination);
            if (!available(destination, actor.getId())) throw new Failure(Problem.DESTINATION_UNAVAILABLE);
            try {
                if (jdbc.update("UPDATE accounts SET email=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND LOWER(email)=LOWER(?)",
                        destination, actor.getId(), row.get("old_email")) != 1) return false;
            } catch (DuplicateKeyException unavailable) {
                throw new Failure(Problem.DESTINATION_UNAVAILABLE);
            }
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
        if(!Boolean.TRUE.equals(changed)) throw new Failure(Problem.INVALID_CODE);
        comms.sendAccountSecurityEmail(email,"Se actualizó tu correo de acceso a GYM VIP","account_email_changed",Map.of("idempotencyKey","email-changed-"+id));
    }
    @org.springframework.scheduling.annotation.Scheduled(cron="0 35 * * * *")
    public void purgeExpired() { jdbc.update("DELETE FROM account_email_changes WHERE created_at<NOW()-INTERVAL '24 hours'"); }
    private boolean available(String email,UUID owner) {
        return !Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM accounts WHERE LOWER(email)=? AND id<>?
              UNION ALL SELECT 1 FROM clients WHERE LOWER(email)=? AND (account_id IS NULL OR account_id<>?))
            """,Boolean.class,email,owner,email,owner));
    }
    public static String normalize(String value) {
        String normalized = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (value == null || value.contains("\r") || value.contains("\n") || normalized.length() > 150
                || !normalized.matches("[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?")
                || normalized.indexOf('@') > 64) {
            throw new Failure(Problem.INVALID_EMAIL);
        }
        return normalized;
    }
}
