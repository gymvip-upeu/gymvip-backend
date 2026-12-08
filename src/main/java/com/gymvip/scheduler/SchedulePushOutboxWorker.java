package com.gymvip.scheduler;

import com.google.firebase.messaging.*;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.service.ScheduleNoticeDetailService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Data-only schedule hints. Provider acceptance is not device delivery or acknowledgement. */
@Service
public class SchedulePushOutboxWorker {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(SchedulePushOutboxWorker.class);
    private final JdbcTemplate jdbc;
    private final FirebaseMessaging messaging;
    private final ScheduleNoticeDetailService notices;
    private final boolean enabled;
    private final TransactionTemplate database,outside;
    public SchedulePushOutboxWorker(JdbcTemplate jdbc,ObjectProvider<FirebaseMessaging> provider,ScheduleNoticeDetailService notices,
            @Value("${comms.push.enabled:true}") boolean enabled,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.messaging=provider.getIfAvailable();this.notices=notices;this.enabled=enabled;
        database=new TransactionTemplate(manager);database.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outside=new TransactionTemplate(manager);outside.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }
    private record Job(UUID id,String key,String recipient,String item,UUID account,UUID client,String session,int retries,UUID claim){}
    private record Binding(UUID id,String family,String token,String session){}
    @Scheduled(fixedDelayString="${PUSH_OUTBOX_POLL_MS:15000}")
    public void process(){if(enabled&&messaging!=null)outside.executeWithoutResult(ignored->dispatch());}
    private List<Job> claim(){return database.execute(ignored->{
        jdbc.update("UPDATE notification_outbox SET status='SKIPPED',error_message='SCHEDULE_EXPIRED',processed_at_utc=CURRENT_TIMESTAMP WHERE channel='PUSH_SCHEDULE' AND status='PENDING' AND created_at_utc<CURRENT_TIMESTAMP-INTERVAL '24 hours'");
        jdbc.update("UPDATE notification_outbox SET status='UNKNOWN',error_message='SCHEDULE_DISPATCH_INTERRUPTED',processed_at_utc=CURRENT_TIMESTAMP WHERE channel='PUSH_SCHEDULE' AND status='PROCESSING' AND push_claimed_at_utc<CURRENT_TIMESTAMP-INTERVAL '10 minutes'");
        var pending=jdbc.query("""
            SELECT id,idempotency_key,recipient,inbox_item_id,owner_account_id,owner_client_id,binding_session_token,retry_count
            FROM notification_outbox WHERE channel='PUSH_SCHEDULE' AND status='PENDING'
            AND (next_attempt_at IS NULL OR next_attempt_at<=CURRENT_TIMESTAMP)
            ORDER BY created_at_utc,id LIMIT 20 FOR UPDATE SKIP LOCKED
            """,(r,n)->new Job(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getString(4),r.getObject(5,UUID.class),r.getObject(6,UUID.class),r.getString(7),r.getInt(8),UUID.randomUUID()));
        var jobs=new ArrayList<Job>();
        for(var job:pending)if(jdbc.update("UPDATE notification_outbox SET status='PROCESSING',push_claim_id=?,push_claimed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'",job.claim(),job.id())==1)jobs.add(job);
        return jobs;
    });}
    private boolean eligible(Job job){
        if(job.account()==null||job.item()==null||job.item().startsWith("schedule:")!=(job.client()==null))return false;
        var emails=jdbc.queryForList("SELECT email FROM accounts WHERE id=? AND status='ACTIVO' AND NOT must_change_password AND NOT directory_only",String.class,job.account());
        if(emails.isEmpty())return false;
        try{var e=notices.pushEligibility(emails.getFirst(),job.item());return job.account().equals(e.accountId())&&e.eligible();}
        catch(AccessDeniedException|ResourceNotFoundException unavailable){return false;}
    }
    private List<Binding> bindings(Job job){
        String family=job.client()==null?"account":"member";UUID selected=null;
        if(job.session()!=null){
            if(job.recipient()==null||!job.recipient().matches(family+":[0-9a-f-]{36}"))return List.of();
            try{selected=UUID.fromString(job.recipient().substring(family.length()+1));}catch(IllegalArgumentException bad){return List.of();}
        }
        String from=job.client()==null?
            " FROM account_device_tokens d JOIN accounts a ON a.id=d.account_id JOIN sessions s ON s.account_id=a.id AND s.token=d.session_token WHERE a.id=? AND (?::uuid IS NULL)":
            " FROM member_device_tokens d JOIN clients c ON c.id=d.client_id JOIN accounts a ON a.id=c.account_id JOIN sessions s ON s.account_id=a.id AND s.token=d.session_token WHERE a.id=? AND c.id=? AND c.status='ACTIVO' AND c.consent_app";
        return jdbc.query("SELECT d.id,d.device_token,d.session_token"+from+" AND d.is_active AND d.platform='ANDROID' AND a.status='ACTIVO' AND NOT a.must_change_password AND NOT a.directory_only AND s.expires_at>CURRENT_TIMESTAMP AND (?::uuid IS NULL OR (d.id=? AND d.session_token=?)) ORDER BY d.updated_at_utc DESC,d.id LIMIT 10",
            (r,n)->new Binding(r.getObject(1,UUID.class),family,r.getString(2),r.getString(3)),job.account(),job.client(),selected,selected,job.session());
    }
    private void dispatch(){
        for(var job:claim()){
            try{dispatchOne(job);}catch(RuntimeException localFailure){
                // Never convert a local failure, including one AFTER send, into an automatic retry.
                try{finish(job,"UNKNOWN","SCHEDULE_LOCAL_RESULT_UNKNOWN",null);}
                catch(RuntimeException persistenceUnavailable){LOG.warn("Schedule push local result could not be persisted; remaining claims continue without automatic replay");}
            }
        }
    }
    private void dispatchOne(Job job){
        if(!eligible(job)){finish(job,"SKIPPED","SCHEDULE_NOTICE_REVOKED",null);return;}
        var targets=bindings(job);
        if(targets.isEmpty()){finish(job,"SKIPPED","SCHEDULE_BINDING_UNAVAILABLE",null);return;}
        if(job.session()==null){expand(job,targets);return;}
        if(!eligible(job)){finish(job,"SKIPPED","SCHEDULE_NOTICE_REVOKED",null);return;}
        var fresh=bindings(job);
        if(fresh.isEmpty()){finish(job,"SKIPPED","SCHEDULE_BINDING_UNAVAILABLE",null);return;}
        var binding=fresh.getFirst();
        if(jdbc.update("UPDATE notification_outbox SET push_claimed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status='PROCESSING'",job.id(),job.claim())!=1)return;
        var message=Message.builder().setToken(binding.token()).putData("type","GYMVIP_SCHEDULE")
            .putData("accountId",job.account().toString()).putData("itemId",job.item()).putData("sessionTag",digest(binding.session()))
            .setAndroidConfig(AndroidConfig.builder().setPriority(AndroidConfig.Priority.HIGH).setTtl(24*60*60*1000L).build()).build();
        String result;
        try{
            result=messaging.send(message);
        }catch(Exception failure){failure(job,binding,failure);return;}
        // A database failure after send is not a failed provider call and must never schedule another send.
        finish(job,result==null||result.isBlank()?"UNKNOWN":"ACCEPTED",result==null||result.isBlank()?"UNKNOWN_PROVIDER_RESULT":null,result);
    }
    private void expand(Job job,List<Binding> targets){database.executeWithoutResult(ignored->{
        if(jdbc.update("UPDATE notification_outbox SET status='EXPANDED',processed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status='PROCESSING'",job.id(),job.claim())!=1)return;
        for(var binding:targets)jdbc.update("""
            INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,inbox_item_id,owner_account_id,owner_client_id,binding_session_token)
            VALUES (?,?,'PUSH_SCHEDULE',?,'GYM VIP','Cambio de horario disponible',?,?,?,?) ON CONFLICT(idempotency_key) DO NOTHING
            """,UUID.randomUUID(),"schedule_push_"+digest(job.key()+":"+binding.family()+":"+binding.id()+":"+binding.session()),binding.family()+":"+binding.id(),job.item(),job.account(),job.client(),binding.session());
    });}
    private void finish(Job job,String status,String reason,String provider){database.executeWithoutResult(ignored->jdbc.update("UPDATE notification_outbox SET status=?,error_message=?,provider_message_id=COALESCE(?,provider_message_id),processed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status IN ('PROCESSING','UNKNOWN')",status,reason,provider,job.id(),job.claim()));}
    private void failure(Job job,Binding binding,Exception error){
        boolean invalid=error instanceof FirebaseMessagingException f&&f.getMessagingErrorCode()==MessagingErrorCode.UNREGISTERED;
        boolean quota=error instanceof FirebaseMessagingException f&&f.getMessagingErrorCode()==MessagingErrorCode.QUOTA_EXCEEDED;
        int count=job.retries()+1;String status=invalid?"FAILED":quota?(count>=3?"FAILED":"PENDING"):"UNKNOWN";
        database.executeWithoutResult(ignored->{
            if(invalid){String table=binding.family().equals("member")?"member_device_tokens":"account_device_tokens";
                jdbc.update("UPDATE "+table+" SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE id=? AND device_token=? AND session_token=?",binding.id(),binding.token(),binding.session());}
            jdbc.update("""
                UPDATE notification_outbox SET status=?,retry_count=?,error_message=?,processed_at_utc=CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE NULL END,
                next_attempt_at=CURRENT_TIMESTAMP+(?*INTERVAL '1 second') WHERE id=? AND push_claim_id=? AND status='PROCESSING'
                """,status,count,invalid?"UNREGISTERED":quota?"QUOTA_EXCEEDED":"UNKNOWN_PROVIDER_RESULT",!status.equals("PENDING"),30*(1<<Math.min(count-1,3)),job.id(),job.claim());
        });
    }
    private static String digest(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception error){throw new IllegalStateException("No se pudo vincular el aviso de horario.",error);}}
}
