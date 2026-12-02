package com.gymvip.service;

import com.google.firebase.messaging.*;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Platform and anonymous affiliation addresses have independent, revocable bindings. */
@Service
public class AffiliationPushService {
    private final JdbcTemplate jdbc;
    private final FirebaseMessaging messaging;
    private final boolean enabled;
    private final TransactionTemplate database,outsideTransaction;
    private static final String EVENT="CONCAT('affiliation:',r.id,':',(EXTRACT(EPOCH FROM COALESCE(r.updated_at_utc,r.created_at_utc))*1000000)::bigint)";
    public AffiliationPushService(JdbcTemplate jdbc,ObjectProvider<FirebaseMessaging> messaging,
            @Value("${comms.push.enabled:true}") boolean enabled,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.messaging=messaging.getIfAvailable();this.enabled=enabled;
        database=new TransactionTemplate(manager);database.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outsideTransaction=new TransactionTemplate(manager);outsideTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }
    public record RequestDevice(@NotBlank @Size(max=500) String token,
            @NotBlank @Pattern(regexp="ANDROID") String platform,@NotNull UUID installationId,boolean consent) {}
    public record Subscription(UUID subscriptionId,boolean registered) {}
    private record Job(UUID id,String token,String item,UUID account,String session,UUID subscription,int retries,UUID claim) {}

    private UUID administrator(String email,String session){
        List<UUID> accounts=jdbc.query("""
            SELECT a.id FROM accounts a JOIN sessions s ON s.account_id=a.id
            WHERE LOWER(a.email)=LOWER(?) AND a.status='ACTIVO' AND NOT a.must_change_password
            AND s.token=? AND s.expires_at>CURRENT_TIMESTAMP
            AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id='SUPER_ADMIN')
            """,(r,n)->r.getObject(1,UUID.class),email,session);
        if(accounts.isEmpty())throw new AccessDeniedException("Sesión de plataforma no válida.");
        return accounts.getFirst();
    }
    private String token(String value,String platform){
        if(value==null||value.isBlank()||value.length()>500||!"ANDROID".equals(platform))throw new IllegalArgumentException("Dispositivo Android no válido.");
        return value.trim();
    }
    private void lockToken(String token){jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",token);}
    @Transactional
    public Map<String,Object> registerAdministrator(String email,MemberWorkspaceService.DeviceTokenRegistration request,String session){
        UUID account=administrator(email,session);
        String platform=request.platform()==null||request.platform().isBlank()?"ANDROID":request.platform();
        String token=token(request.token(),platform);lockToken(token);
        jdbc.update("UPDATE account_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE device_token=? AND account_id<>?",token,account);
        jdbc.update("""
            INSERT INTO account_device_tokens(account_id,device_token,platform,session_token,is_active)
            VALUES (?,?,'ANDROID',?,true) ON CONFLICT(account_id,device_token)
            DO UPDATE SET session_token=EXCLUDED.session_token,is_active=true,updated_at_utc=CURRENT_TIMESTAMP
            """,account,token,session);
        return Map.of("registered",true,"platform","ANDROID");
    }
    @Transactional
    public Map<String,Object> unregisterAdministrator(String email,MemberWorkspaceService.DeviceTokenRegistration request,String session){
        UUID account=administrator(email,session);String token=token(request.token(),"ANDROID");
        jdbc.update("UPDATE account_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE account_id=? AND device_token=? AND session_token=?",account,token,session);
        return Map.of("unregistered",true);
    }
    private UUID request(String code,boolean lock){
        if(code==null||!code.matches("(?i)GYM-[0-9a-f]{28}"))throw new ResourceNotFoundException("Código de seguimiento no encontrado.");
        List<UUID> found=jdbc.query("SELECT id FROM organization_requests WHERE UPPER(tracking_code)=UPPER(?)"+(lock?" FOR UPDATE":""),(r,n)->r.getObject(1,UUID.class),code);
        if(found.isEmpty())throw new ResourceNotFoundException("Código de seguimiento no encontrado.");
        return found.getFirst();
    }
    @Transactional
    public Subscription subscribe(String code,RequestDevice device){
        if(device==null||device.installationId()==null||!device.consent())throw new IllegalArgumentException("Acepta los avisos de esta solicitud para registrar el dispositivo.");
        String token=token(device.token(),device.platform());UUID request=request(code,true);lockToken(token);
        var existing=jdbc.query("SELECT id,device_token FROM company_request_device_tokens WHERE request_id=? AND installation_id=? AND is_active",
                (r,n)->Map.entry(r.getObject(1,UUID.class),r.getString(2)),request,device.installationId());
        if(!existing.isEmpty()&&existing.getFirst().getValue().equals(token))return new Subscription(existing.getFirst().getKey(),true);
        Long count=jdbc.queryForObject("SELECT count(*) FROM company_request_device_tokens WHERE request_id=? AND is_active AND installation_id<>?",Long.class,request,device.installationId());
        if(count!=null&&count>=5)throw new ConflictException("Esta solicitud ya tiene cinco dispositivos activos. Revoca uno antes de añadir otro.");
        jdbc.update("UPDATE company_request_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE is_active AND (device_token=? OR (request_id=? AND installation_id=?))",token,request,device.installationId());
        UUID subscription=UUID.randomUUID();
        jdbc.update("INSERT INTO company_request_device_tokens(id,request_id,installation_id,device_token,platform,consent) VALUES (?,?,?,?,'ANDROID',true)",subscription,request,device.installationId(),token);
        return new Subscription(subscription,true);
    }
    @Transactional(readOnly=true)
    public Subscription subscription(String code,UUID installation){
        UUID request=request(code,false);
        var subscriptions=jdbc.query("SELECT id FROM company_request_device_tokens WHERE request_id=? AND installation_id=? AND is_active AND consent",(r,n)->r.getObject(1,UUID.class),request,installation);
        return new Subscription(subscriptions.isEmpty()?null:subscriptions.getFirst(),!subscriptions.isEmpty());
    }
    @Transactional
    public void unsubscribe(String code,UUID installation){
        UUID request=request(code,true);
        jdbc.update("UPDATE company_request_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE request_id=? AND installation_id=? AND is_active",request,installation);
    }

    // Separate channel prevents the member worker or communications relay from claiming these jobs.
    @Scheduled(fixedDelayString="${PUSH_OUTBOX_POLL_MS:15000}")
    public void process(){
        if(!enabled||messaging==null)return;
        outsideTransaction.executeWithoutResult(ignored->dispatch());
    }
    private List<Job> claim(){
        return database.execute(ignored->{
            jdbc.update("UPDATE notification_outbox SET status='UNKNOWN',error_message='UNKNOWN_INTERRUPTED_DISPATCH',processed_at_utc=CURRENT_TIMESTAMP WHERE channel='PUSH_AFFILIATION' AND status='PROCESSING' AND push_claimed_at_utc<CURRENT_TIMESTAMP-INTERVAL '10 minutes'");
            jdbc.update("UPDATE notification_outbox SET status='SKIPPED',error_message='EXPIRED',processed_at_utc=CURRENT_TIMESTAMP WHERE channel='PUSH_AFFILIATION' AND status='PENDING' AND created_at_utc<CURRENT_TIMESTAMP-INTERVAL '24 hours'");
            var pending=jdbc.query("""
                SELECT id,recipient,inbox_item_id,owner_account_id,binding_session_token,owner_request_subscription_id,retry_count
                FROM notification_outbox WHERE channel='PUSH_AFFILIATION' AND status='PENDING'
                AND (next_attempt_at IS NULL OR next_attempt_at<=CURRENT_TIMESTAMP)
                ORDER BY created_at_utc,id LIMIT 20 FOR UPDATE SKIP LOCKED
                """,(r,n)->new Job(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getObject(4,UUID.class),r.getString(5),r.getObject(6,UUID.class),r.getInt(7),UUID.randomUUID()));
            List<Job> claimed=new ArrayList<>();
            for(Job job:pending)if(jdbc.update("UPDATE notification_outbox SET status='PROCESSING',push_claim_id=?,push_claimed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'",job.claim(),job.id())==1)claimed.add(job);
            return claimed;
        });
    }
    private boolean valid(Job job){
        if(job.account()!=null)return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM account_device_tokens d JOIN accounts a ON a.id=d.account_id
            JOIN sessions s ON s.account_id=a.id AND s.token=d.session_token
            WHERE d.account_id=? AND d.device_token=? AND d.session_token=? AND d.is_active
            AND a.status='ACTIVO' AND NOT a.must_change_password AND s.expires_at>CURRENT_TIMESTAMP
            AND EXISTS(SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id='SUPER_ADMIN')
            AND NOT EXISTS(SELECT 1 FROM staff_inbox_reads x WHERE x.account_id=a.id AND x.item_id=?)
            AND NOT EXISTS(SELECT 1 FROM inbox_archives x WHERE x.account_id=a.id AND x.item_id=?)
            AND EXISTS(SELECT 1 FROM organization_requests r WHERE
            """+EVENT+"=?))",Boolean.class,job.account(),job.token(),job.session(),job.item(),job.item(),job.item()));
        return job.subscription()!=null&&Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM company_request_device_tokens d JOIN organization_requests r ON r.id=d.request_id
            WHERE d.id=? AND d.device_token=? AND d.is_active AND d.consent AND
            """+EVENT+"=?)",Boolean.class,job.subscription(),job.token(),job.item()));
    }
    private void dispatch(){
        for(Job job:claim()){
            if(jdbc.update("UPDATE notification_outbox SET push_claimed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status='PROCESSING'",job.id(),job.claim())!=1)continue;
            if(!valid(job)){finish(job,"SKIPPED","BINDING_OR_NOTICE_REVOKED",null);continue;}
            Message.Builder message=Message.builder().setToken(job.token()).putData("itemId",job.item())
                    .setAndroidConfig(AndroidConfig.builder().setPriority(AndroidConfig.Priority.HIGH).setTtl(24*60*60*1000L).build());
            if(job.account()!=null)message.putData("type","GYMVIP_AFFILIATION").putData("accountId",job.account().toString()).putData("sessionTag",digest(job.session()));
            else message.putData("type","GYMVIP_AFFILIATION_TRACKING").putData("subscriptionId",job.subscription().toString());
            String provider;
            try{provider=messaging.send(message.build());}
            catch(Exception failure){failure(job,failure);continue;}
            // Never mistake a post-acceptance database failure for a failed provider call.
            if(provider==null||provider.isBlank())finish(job,"UNKNOWN","UNKNOWN_PROVIDER_RESULT",null);
            else finish(job,"ACCEPTED",null,provider);
        }
    }
    private void finish(Job job,String status,String error,String provider){
        database.executeWithoutResult(ignored->jdbc.update("UPDATE notification_outbox SET status=?,error_message=?,provider_message_id=?,processed_at_utc=CURRENT_TIMESTAMP WHERE id=? AND push_claim_id=? AND status IN ('PROCESSING','UNKNOWN')",status,error,provider,job.id(),job.claim()));
    }
    private void failure(Job job,Exception error){
        boolean invalid=error instanceof FirebaseMessagingException f&&f.getMessagingErrorCode()==MessagingErrorCode.UNREGISTERED;
        boolean quota=error instanceof FirebaseMessagingException f&&f.getMessagingErrorCode()==MessagingErrorCode.QUOTA_EXCEEDED;
        int retries=job.retries()+1;String status=invalid?"FAILED":quota?(retries>=3?"FAILED":"PENDING"):"UNKNOWN";
        database.executeWithoutResult(ignored->{
            if(invalid){
                if(job.account()!=null)jdbc.update("UPDATE account_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE account_id=? AND device_token=? AND session_token=?",job.account(),job.token(),job.session());
                else jdbc.update("UPDATE company_request_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE id=? AND device_token=?",job.subscription(),job.token());
            }
            jdbc.update("""
                UPDATE notification_outbox SET status=?,retry_count=?,error_message=?,
                processed_at_utc=CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE NULL END,
                next_attempt_at=CURRENT_TIMESTAMP+(? * INTERVAL '1 second') WHERE id=? AND push_claim_id=? AND status='PROCESSING'
                """,status,retries,invalid?"UNREGISTERED":quota?"QUOTA_EXCEEDED":"UNKNOWN_PROVIDER_RESULT",!status.equals("PENDING"),30*(1<<Math.min(retries-1,3)),job.id(),job.claim());
        });
    }
    private static String digest(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception failure){throw new IllegalStateException("No se pudo validar la sesión.",failure);}
    }
}
