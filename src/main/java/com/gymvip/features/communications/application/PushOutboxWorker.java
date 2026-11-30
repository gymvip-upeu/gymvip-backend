package com.gymvip.features.communications.application;

import com.google.firebase.messaging.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@Service
public class PushOutboxWorker {
    private final JdbcTemplate jdbc;
    private final FirebaseMessaging messaging;
    private final boolean enabled;
    private final TransactionTemplate database;
    private final TransactionTemplate outsideTransaction;
    public PushOutboxWorker(JdbcTemplate jdbc,ObjectProvider<FirebaseMessaging> messaging,
            @Value("${comms.push.enabled:true}") boolean enabled,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.messaging=messaging.getIfAvailable();this.enabled=enabled;
        database=new TransactionTemplate(manager);
        database.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outsideTransaction=new TransactionTemplate(manager);
        outsideTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }
    public record Pending(UUID id,String key,String recipient,String itemId,UUID owner,String session,int retries) {}
    public record Binding(String token,UUID clientId,UUID accountId,String session) {}
    private record Claim(Pending job,UUID id) {}

    @Scheduled(fixedDelayString="${PUSH_OUTBOX_POLL_MS:15000}")
    public void process() {
        if(!enabled || messaging==null)return;
        // Also suspends a transaction when invoked directly, without relying on self-invocation proxies.
        outsideTransaction.executeWithoutResult(ignored->dispatch());
    }
    private List<Claim> claim() {
        return database.execute(ignored->{
            jdbc.update("UPDATE notification_outbox SET status='SKIPPED',error_message='Push caducado; aviso conservado en bandeja',processed_at_utc=CURRENT_TIMESTAMP WHERE channel='PUSH' AND status='PENDING' AND created_at_utc<CURRENT_TIMESTAMP-INTERVAL '24 hours'");
            // Never re-send an interrupted/uncertain dispatch automatically. The inbox is durable.
            jdbc.update("UPDATE notification_outbox SET status='UNKNOWN',error_message='Dispatch interrumpido; requiere conciliacion',processed_at_utc=CURRENT_TIMESTAMP WHERE channel='PUSH' AND status='PROCESSING' AND push_claimed_at_utc<CURRENT_TIMESTAMP-INTERVAL '10 minutes'");
            List<Pending> jobs=jdbc.query("""
                SELECT id,idempotency_key,recipient,inbox_item_id,owner_client_id,binding_session_token,retry_count
                FROM notification_outbox WHERE channel='PUSH' AND status='PENDING'
                AND (next_attempt_at IS NULL OR next_attempt_at<=CURRENT_TIMESTAMP)
                ORDER BY created_at_utc LIMIT 20 FOR UPDATE SKIP LOCKED
                """,(r,n)->new Pending(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getString(4),r.getObject(5,UUID.class),r.getString(6),r.getInt(7)));
            List<Claim> claims=new ArrayList<>();
            for(Pending job:jobs){
                UUID id=UUID.randomUUID();
                if(jdbc.update("UPDATE notification_outbox SET status='PROCESSING',push_claim_id=?,push_claimed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'",id,job.id())==1)claims.add(new Claim(job,id));
            }
            return claims;
        });
    }
    private void dispatch() {
        for(Claim claim:claim()) {
            Pending candidate=claim.job();
            Pending job=candidate.itemId()==null && candidate.key().startsWith("order_notice_")
                ? new Pending(candidate.id(),candidate.key(),candidate.recipient(),"ORDERS",candidate.owner(),candidate.session(),candidate.retries()) : candidate;
            if(job.itemId()==null){skip(claim,"Sin aviso de destino verificable");continue;}
            if(job.owner()==null){expand(claim,job);continue;}
            if(jdbc.update("UPDATE notification_outbox SET push_claimed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status='PROCESSING'",job.id(),claim.id())!=1)continue;
            // Re-check session, device, consent and notice immediately before the remote call.
            var targets=bindings(job);
            if(targets.isEmpty()){skip(claim,"Sin sesion, dispositivo, consentimiento o aviso vigente");continue;}
            Binding binding=targets.getFirst();
            String providerId;
            try {
                providerId=messaging.send(Message.builder().setToken(binding.token())
                    .putData("type",job.itemId().equals("ORDERS")?"GYMVIP_ORDERS":"GYMVIP_INBOX")
                    .putData("itemId",job.itemId()).putData("accountId",binding.accountId().toString())
                    .putData("sessionTag",digest(binding.session()))
                    .setAndroidConfig(AndroidConfig.builder().setPriority(AndroidConfig.Priority.HIGH).setTtl(24*60*60*1000L).build()).build());
            } catch(Exception error){failure(claim,binding,error);continue;}
            // A database failure here must NOT be caught as a failed send and scheduled again.
            if(providerId==null || providerId.isBlank()){skipAsUnknown(claim);continue;}
            database.executeWithoutResult(ignored->jdbc.update("UPDATE notification_outbox SET status='ACCEPTED',provider_message_id=?,processed_at_utc=CURRENT_TIMESTAMP,error_message=NULL WHERE id=? AND push_claim_id=? AND status IN ('PROCESSING','UNKNOWN')",providerId,job.id(),claim.id()));
        }
    }
    private void expand(Claim claim,Pending job) {
        database.executeWithoutResult(ignored->{
            if(jdbc.update("UPDATE notification_outbox SET status='EXPANDED',processed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status='PROCESSING'",job.id(),claim.id())!=1)return;
            for(Binding binding:bindings(job))jdbc.update("""
                INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,status,
                    inbox_item_id,owner_client_id,binding_session_token)
                VALUES (?,?,'PUSH',?,'GYM VIP','Nuevo aviso disponible','PENDING',?,?,?)
                ON CONFLICT(idempotency_key) DO NOTHING
                """,UUID.randomUUID(),"push_"+digest(job.key()+":"+binding.token()+":"+binding.session()),binding.token(),job.itemId(),binding.clientId(),binding.session());
        });
    }
    private void failure(Claim claim,Binding binding,Exception error) {
        boolean invalid=error instanceof FirebaseMessagingException f && f.getMessagingErrorCode()==MessagingErrorCode.UNREGISTERED;
        boolean rejected=error instanceof FirebaseMessagingException f && f.getMessagingErrorCode()==MessagingErrorCode.QUOTA_EXCEEDED;
        int retries=claim.job().retries()+1;
        String status=invalid?"FAILED":rejected?(retries>=3?"FAILED":"PENDING"):"UNKNOWN";
        database.executeWithoutResult(ignored->{
            if(invalid)jdbc.update("UPDATE member_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE device_token=? AND client_id=? AND session_token=?",binding.token(),binding.clientId(),binding.session());
            jdbc.update("""
                UPDATE notification_outbox SET retry_count=?,status=?,error_message=?,
                    processed_at_utc=CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE NULL END,
                    next_attempt_at=CURRENT_TIMESTAMP+(? * INTERVAL '1 second')
                WHERE id=? AND push_claim_id=? AND status='PROCESSING'
                """,retries,status,invalid?"UNREGISTERED":rejected?"QUOTA_EXCEEDED":"UNKNOWN_PROVIDER_RESULT",!status.equals("PENDING"),30*(1<<Math.min(retries-1,3)),claim.job().id(),claim.id());
        });
    }
    private void skipAsUnknown(Claim claim){database.executeWithoutResult(ignored->jdbc.update("UPDATE notification_outbox SET status='UNKNOWN',error_message='Sin confirmacion verificable del proveedor',processed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status='PROCESSING'",claim.job().id(),claim.id()));}
    private void skip(Claim claim,String reason){database.executeWithoutResult(ignored->jdbc.update("UPDATE notification_outbox SET status='SKIPPED',error_message=?,processed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status='PROCESSING'",reason,claim.job().id(),claim.id()));}

    private List<Binding> bindings(Pending job) {
        return jdbc.query("""
            SELECT d.device_token,c.id,c.account_id,d.session_token FROM member_device_tokens d
            JOIN clients c ON c.id=d.client_id JOIN accounts a ON a.id=c.account_id
            JOIN sessions s ON s.token=d.session_token AND s.account_id=c.account_id
            WHERE d.is_active=true AND c.status='ACTIVO' AND a.status='ACTIVO' AND c.consent_app=true
            AND s.expires_at>CURRENT_TIMESTAMP
            AND (? IN ('ALL_MEMBERS','ALL_ACTIVE_MEMBERS') OR c.id::text=? OR d.device_token=?)
            AND (CAST(? AS uuid) IS NULL OR (c.id=CAST(? AS uuid) AND d.session_token=? AND d.device_token=?))
            AND (EXISTS(SELECT 1 FROM sent_reminder_dispatches n WHERE n.id::text=? AND n.client_id=c.id AND n.channel='APP' AND n.status='DISPONIBLE')
                OR EXISTS(SELECT 1 FROM class_reservation_events e JOIN class_reservations r ON r.id=e.reservation_id
                    WHERE e.id::text=? AND r.client_id=c.id)
                OR EXISTS(SELECT 1 FROM gym_announcements g WHERE g.id::text=? AND g.is_active=true
                    AND g.organization_id=COALESCE(a.organization_id, CAST(? AS uuid))) OR ?='ORDERS')
        """, (r, n) -> new Binding(r.getString(1), r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getString(4)),
                job.recipient(), job.recipient(), job.recipient(), job.owner(), job.owner(), job.session(), job.recipient(), job.itemId(), job.itemId(), job.itemId(),
                com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID, job.itemId());
    }


    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
