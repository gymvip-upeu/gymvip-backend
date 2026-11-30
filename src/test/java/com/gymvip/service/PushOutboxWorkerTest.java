package com.gymvip.service;

import com.gymvip.features.communications.application.PushOutboxWorker;
import com.google.firebase.messaging.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class PushOutboxWorkerTest {
    @Test void firebaseDispatchMustNotHoldTheCallersTransaction() throws Exception {
        var jdbc=mock(JdbcTemplate.class);var messaging=mock(FirebaseMessaging.class);
        var job=job(0);jobs(jdbc,job);binding(jdbc,job);
        when(messaging.send(any(Message.class))).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),
                    "FCM must run with the caller transaction suspended");
            return "projects/test/messages/accepted";
        });
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {worker(jdbc,provider(messaging),true).process();}
        finally {org.springframework.transaction.support.TransactionSynchronizationManager.clear();}
    }
    private PushOutboxWorker worker(JdbcTemplate jdbc,ObjectProvider<FirebaseMessaging> provider,boolean enabled) {
        return new PushOutboxWorker(jdbc,provider,enabled,new LocalTransactions());
    }
    static class LocalTransactions extends org.springframework.transaction.support.AbstractPlatformTransactionManager {
        protected Object doGetTransaction(){return new Object();}
        protected boolean isExistingTransaction(Object transaction){return org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive();}
        protected void doBegin(Object transaction,org.springframework.transaction.TransactionDefinition definition){}
        protected Object doSuspend(Object transaction){return new Object();}
        protected void doResume(Object transaction,Object suspended){}
        protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status){}
        protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status){}
    }
    @Test void databaseFailureAfterAcceptanceNeverSchedulesAnotherDelivery() throws Exception {
        var jdbc=mock(JdbcTemplate.class);var messaging=mock(FirebaseMessaging.class);
        var job=job(0);jobs(jdbc,job);binding(jdbc,job);
        when(messaging.send(any(Message.class))).thenReturn("accepted");
        doThrow(new IllegalStateException("database unavailable")).when(jdbc).update(contains("status='ACCEPTED'"),anyString(),eq(job.id()),any(UUID.class));
        assertThrows(IllegalStateException.class,()->worker(jdbc,provider(messaging),true).process());
        verify(jdbc,never()).update(contains("SET retry_count=?"),any(Object[].class));
        verify(messaging,times(1)).send(any(Message.class));
    }
    @Test void lostClaimNeverSendsToFirebase() {
        var jdbc=mock(JdbcTemplate.class);var messaging=mock(FirebaseMessaging.class);
        var job=job(0);jobs(jdbc,job);binding(jdbc,job);
        when(jdbc.update(contains("SET status='PROCESSING'"),any(UUID.class),eq(job.id()))).thenReturn(0);
        worker(jdbc,provider(messaging),true).process();verifyNoInteractions(messaging);
    }
    @SuppressWarnings("unchecked")
    private ObjectProvider<FirebaseMessaging> provider(FirebaseMessaging messaging) {
        var provider=mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(messaging);
        return provider;
    }
    private PushOutboxWorker.Pending job(int retries) {
        return new PushOutboxWorker.Pending(UUID.randomUUID(),"fixture","private-test-device-token",UUID.randomUUID().toString(),UUID.randomUUID(),"session-test",retries);
    }
    private void jobs(JdbcTemplate jdbc,PushOutboxWorker.Pending job) {
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        when(jdbc.query(contains("FROM notification_outbox"),any(RowMapper.class))).thenReturn(List.of(job));
    }
    private void binding(JdbcTemplate jdbc,PushOutboxWorker.Pending job) {
        when(jdbc.query(contains("FROM member_device_tokens"),any(RowMapper.class),any(Object[].class)))
            .thenReturn(List.of(new PushOutboxWorker.Binding(job.recipient(),job.owner(),UUID.randomUUID(),job.session())));
    }
    @Test void missingFirebaseDoesNotProcessOrPretendToSend() {
        var jdbc=mock(JdbcTemplate.class);
        worker(jdbc,provider(null),true).process();
        verifyNoInteractions(jdbc);
    }
    @Test void disabledPushDoesNotProcessEvenWhenSdkExists() {
        var jdbc=mock(JdbcTemplate.class); var messaging=mock(FirebaseMessaging.class);
        worker(jdbc,provider(messaging),false).process();
        verifyNoInteractions(jdbc,messaging);
    }
    @Test void revokedSessionDeviceConsentOrNoticePreventsQueuedPush() {
        var jdbc=mock(JdbcTemplate.class); var messaging=mock(FirebaseMessaging.class);
        var job=job(0); jobs(jdbc,job);
        worker(jdbc,provider(messaging),true).process();
        verifyNoInteractions(messaging);
        verify(jdbc).update(contains("status='SKIPPED',error_message=?"),anyString(),eq(job.id()),any(UUID.class));
    }
    @Test void uncertainProviderResultIsNotRetriedOrExposed() throws Exception {
        var jdbc=mock(JdbcTemplate.class); var messaging=mock(FirebaseMessaging.class);
        var job=job(2); jobs(jdbc,job); binding(jdbc,job);
        when(messaging.send(any(Message.class))).thenThrow(new IllegalStateException("sensitive details"));
        worker(jdbc,provider(messaging),true).process();
        verify(jdbc).update(contains("SET retry_count=?"),eq(3),eq("UNKNOWN"),eq("UNKNOWN_PROVIDER_RESULT"),eq(true),eq(120),eq(job.id()),any(UUID.class));
    }
    @Test void acceptedPushContainsOnlyNavigationAndNeverClaimsDelivery() throws Exception {
        var jdbc=mock(JdbcTemplate.class); var messaging=mock(FirebaseMessaging.class);
        var job=job(0); jobs(jdbc,job); binding(jdbc,job);
        when(messaging.send(any(Message.class))).thenReturn("projects/test/messages/accepted");
        worker(jdbc,provider(messaging),true).process();
        var message=org.mockito.ArgumentCaptor.forClass(Message.class);
        verify(messaging).send(message.capture());
        String json=new com.google.gson.Gson().toJson(message.getValue());
        assertTrue(json.contains(job.itemId())); assertTrue(json.contains("sessionTag"));
        assertFalse(json.contains("notification")); assertFalse(json.contains("plan"));
        verify(jdbc).update(contains("status='ACCEPTED'"),eq("projects/test/messages/accepted"),eq(job.id()),any(UUID.class));
    }
    @Test void missingDestinationIsNotSentToAnArbitraryScreen() {
        var jdbc=mock(JdbcTemplate.class); var messaging=mock(FirebaseMessaging.class);
        var job=new PushOutboxWorker.Pending(UUID.randomUUID(),"legacy","ALL_MEMBERS",null,null,null,0); jobs(jdbc,job);
        worker(jdbc,provider(messaging),true).process();
        verifyNoInteractions(messaging);
    }
}
