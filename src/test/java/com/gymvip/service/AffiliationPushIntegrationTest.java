package com.gymvip.service;

import com.google.firebase.messaging.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
class AffiliationPushIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired AffiliationPushService push;
    final List<UUID> actors=new ArrayList<>();
    final List<String> requests=new ArrayList<>();
    @AfterEach void cleanFixtures(){
        requests.forEach(code->jdbc.update("DELETE FROM organization_requests WHERE tracking_code=?",code));
        actors.forEach(id->jdbc.update("DELETE FROM accounts WHERE id=?",id));
    }
    record Actor(UUID id,String email,String session) {}
    Actor actor(String role){
        UUID id=UUID.randomUUID();String email=id+"@example.test",session=UUID.randomUUID().toString();
        actors.add(id);
        jdbc.update("INSERT INTO accounts(id,email,password_hash,status) VALUES (?,?,?,'ACTIVO')",id,email,"unused-test-only");
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);
        jdbc.update("INSERT INTO sessions(token,account_id,expires_at) VALUES (?,?,CURRENT_TIMESTAMP+INTERVAL '1 hour')",session,id);
        return new Actor(id,email,session);
    }
    String request(){
        UUID id=UUID.randomUUID();String tracking="GYM-"+id.toString().replace("-","").substring(0,28).toUpperCase();
        requests.add(tracking);
        jdbc.update("""
            INSERT INTO organization_requests(id,tracking_code,business_name,ruc,city,district,contact_name,contact_email,contact_phone)
            VALUES (?,?,'Private company','20100070970','Lima','Lima','Private contact','private@example.test','+51999999999')
            """,id,tracking);
        return tracking;
    }
    MemberWorkspaceService.DeviceTokenRegistration device(String token){return new MemberWorkspaceService.DeviceTokenRegistration(token,"ANDROID","QA");}
    AffiliationPushService.RequestDevice guest(String token,UUID installation,boolean consent){return new AffiliationPushService.RequestDevice(token,"ANDROID",installation,consent);}
    void review(String code){jdbc.update("UPDATE organization_requests SET status='RECHAZADA',updated_at_utc=updated_at_utc+INTERVAL '1 second' WHERE tracking_code=?",code);}
    @SuppressWarnings("unchecked")
    AffiliationPushService worker(FirebaseMessaging messaging){
        ObjectProvider<FirebaseMessaging> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(messaging);
        return new AffiliationPushService(jdbc,provider,true,transactions);
    }
    @Test void registrationRejectsEnterpriseAndForeignOrExpiredSession(){
        Actor admin=actor("SUPER_ADMIN"),other=actor("SUPER_ADMIN"),enterprise=actor("ADMIN_EMPRESA");
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->push.registerAdministrator(enterprise.email(),device("qa-enterprise"),enterprise.session()));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->push.registerAdministrator(admin.email(),device("qa-foreign"),other.session()));
        jdbc.update("UPDATE sessions SET expires_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE token=?",admin.session());
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->push.registerAdministrator(admin.email(),device("qa-expired"),admin.session()));
    }
    @Test void platformUnregisterAcceptsExistingTokenOnlyContract(){
        Actor admin=actor("SUPER_ADMIN");String token="qa-unregister-"+admin.id();
        push.registerAdministrator(admin.email(),device(token),admin.session());
        push.unregisterAdministrator(admin.email(),new MemberWorkspaceService.DeviceTokenRegistration(token,null,null),admin.session());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM account_device_tokens WHERE account_id=? AND is_active",Integer.class,admin.id()));
    }
    @Test void guestCapabilityConsentLimitAndRevocationAreEnforced(){
        String code=request(),other=request();UUID install=UUID.randomUUID();String token="qa-guest-"+install;
        assertThrows(IllegalArgumentException.class,()->push.subscribe(code,guest(token,install,false)));
        assertThrows(com.gymvip.exception.ResourceNotFoundException.class,()->push.subscribe("GYM-0000000000000000000000000000",guest(token,install,true)));
        var first=push.subscribe(code,guest(token,install,true));var again=push.subscribe(code,guest(token,install,true));
        assertEquals(first.subscriptionId(),again.subscriptionId());assertTrue(push.subscription(code,install).registered());
        assertFalse(push.subscription(other,install).registered());push.unsubscribe(other,install);assertTrue(push.subscription(code,install).registered());
        for(int n=0;n<4;n++)push.subscribe(code,guest(token+n,UUID.randomUUID(),true));
        assertThrows(com.gymvip.exception.ConflictException.class,()->push.subscribe(code,guest(token+"overflow",UUID.randomUUID(),true)));
        push.unsubscribe(code,install);assertFalse(push.subscription(code,install).registered());assertNull(push.subscription(code,install).subscriptionId());
        var rebound=push.subscribe(code,guest(token,install,true));assertNotEquals(first.subscriptionId(),rebound.subscriptionId());
    }
    @Test void transactionRollbackDoesNotPublishAffiliationJob(){
        Actor admin=actor("SUPER_ADMIN");push.registerAdministrator(admin.email(),device("qa-rollback-"+admin.id()),admin.session());
        long before=jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE owner_account_id=?",Long.class,admin.id());
        new TransactionTemplate(transactions).executeWithoutResult(tx->{request();tx.setRollbackOnly();});
        assertEquals(before,jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE owner_account_id=?",Long.class,admin.id()));
    }
    @Test void revokedSessionReadNoticeAndTokenRebindSuppressQueuedPush() throws Exception {
        Actor admin=actor("SUPER_ADMIN");String token="qa-stale-"+admin.id();push.registerAdministrator(admin.email(),device(token),admin.session());
        String code=request();
        jdbc.update("UPDATE sessions SET expires_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE token=?",admin.session());
        var messaging=mock(FirebaseMessaging.class);worker(messaging).process();
        assertEquals("SKIPPED",jdbc.queryForObject("SELECT status FROM notification_outbox WHERE owner_account_id=? ORDER BY created_at_utc DESC LIMIT 1",String.class,admin.id()));
        Actor live=actor("SUPER_ADMIN");String fresh="qa-read-"+live.id();push.registerAdministrator(live.email(),device(fresh),live.session());
        request();
        jdbc.update("INSERT INTO staff_inbox_reads(id,account_id,item_id) SELECT gen_random_uuid(),?,inbox_item_id FROM notification_outbox WHERE owner_account_id=?",live.id(),live.id());
        worker(messaging).process();
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE owner_account_id=? AND status='ACCEPTED'",Integer.class,live.id()));
        UUID install=UUID.randomUUID();push.subscribe(code,guest(fresh,install,true));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM account_device_tokens WHERE device_token=? AND is_active",Integer.class,fresh));
    }
    @Test void acceptedGuestPushIsGenericOutsideTransactionAndIdempotent() throws Exception {
        String code=request();UUID install=UUID.randomUUID();var receipt=push.subscribe(code,guest("qa-accepted-"+install,install,true));review(code);
        var messaging=mock(FirebaseMessaging.class);when(messaging.send(any())).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());return "projects/qa/messages/affiliation";
        });
        worker(messaging).process();worker(messaging).process();
        var capture=org.mockito.ArgumentCaptor.forClass(Message.class);verify(messaging,atLeastOnce()).send(capture.capture());
        var messages=capture.getAllValues().stream().map(m->new com.google.gson.Gson().toJson(m)).filter(s->s.contains(receipt.subscriptionId().toString())).toList();
        assertEquals(1,messages.size());String json=messages.getFirst();assertTrue(json.contains("GYMVIP_AFFILIATION_TRACKING"));
        assertFalse(json.contains(code));assertFalse(json.contains("private@example.test"));assertFalse(json.contains("Private company"));assertFalse(json.contains("password"));
        assertEquals("ACCEPTED",jdbc.queryForObject("SELECT status FROM notification_outbox WHERE owner_request_subscription_id=?",String.class,receipt.subscriptionId()));
    }
    @Test void uncertainDispatchAndInterruptedClaimNeverRetry() throws Exception {
        String code=request();UUID install=UUID.randomUUID();var receipt=push.subscribe(code,guest("qa-unknown-"+install,install,true));review(code);
        var messaging=mock(FirebaseMessaging.class);when(messaging.send(any())).thenThrow(new IllegalStateException("private provider body"));
        worker(messaging).process();worker(messaging).process();
        assertEquals("UNKNOWN",jdbc.queryForObject("SELECT status FROM notification_outbox WHERE owner_request_subscription_id=?",String.class,receipt.subscriptionId()));
        verify(messaging,times(1)).send(any());
        assertFalse(jdbc.queryForObject("SELECT error_message FROM notification_outbox WHERE owner_request_subscription_id=?",String.class,receipt.subscriptionId()).contains("private"));
        String other=request();UUID second=UUID.randomUUID();var waiting=push.subscribe(other,guest("qa-interrupted-"+second,second,true));review(other);
        jdbc.update("UPDATE notification_outbox SET status='PROCESSING',push_claim_id=?,push_claimed_at_utc=CURRENT_TIMESTAMP-INTERVAL '11 minutes' WHERE owner_request_subscription_id=?",UUID.randomUUID(),waiting.subscriptionId());
        worker(messaging).process();assertEquals("UNKNOWN",jdbc.queryForObject("SELECT status FROM notification_outbox WHERE owner_request_subscription_id=?",String.class,waiting.subscriptionId()));
    }
    @Test void roleLossAndGuestRevocationPreventDeliveryAndRepeatedStatusDoesNotDuplicate() throws Exception {
        Actor admin=actor("SUPER_ADMIN");push.registerAdministrator(admin.email(),device("qa-role-loss-"+admin.id()),admin.session());
        String code=request();UUID install=UUID.randomUUID();var receipt=push.subscribe(code,guest("qa-revoke-"+install,install,true));review(code);
        long before=jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE owner_request_subscription_id=?",Long.class,receipt.subscriptionId());
        review(code);
        assertEquals(before,jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE owner_request_subscription_id=?",Long.class,receipt.subscriptionId()));
        jdbc.update("DELETE FROM account_roles WHERE account_id=?",admin.id());
        push.unsubscribe(code,install);
        var messaging=mock(FirebaseMessaging.class);worker(messaging).process();verifyNoInteractions(messaging);
        assertEquals("SKIPPED",jdbc.queryForObject("SELECT status FROM notification_outbox WHERE owner_request_subscription_id=?",String.class,receipt.subscriptionId()));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE owner_account_id=? AND status='ACCEPTED'",Integer.class,admin.id()));
    }
    @Test void invalidFirebaseTokenIsDeactivatedWithoutExposingProviderDetails() throws Exception {
        String code=request();UUID install=UUID.randomUUID();var receipt=push.subscribe(code,guest("qa-invalid-"+install,install,true));review(code);
        var error=mock(FirebaseMessagingException.class);when(error.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNREGISTERED);
        var messaging=mock(FirebaseMessaging.class);when(messaging.send(any())).thenThrow(error);
        worker(messaging).process();assertFalse(push.subscription(code,install).registered());
        assertEquals("FAILED",jdbc.queryForObject("SELECT status FROM notification_outbox WHERE owner_request_subscription_id=?",String.class,receipt.subscriptionId()));
        assertEquals("UNREGISTERED",jdbc.queryForObject("SELECT error_message FROM notification_outbox WHERE owner_request_subscription_id=?",String.class,receipt.subscriptionId()));
    }
}
