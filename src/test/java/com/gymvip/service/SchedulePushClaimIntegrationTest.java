package com.gymvip.service;

import com.google.firebase.messaging.FirebaseMessaging;
import com.gymvip.scheduler.SchedulePushOutboxWorker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real PostgreSQL claims; Firebase and notice policy stay mocked. No application schedulers run. */
@JdbcTest(properties = {"spring.config.import=", "comms.push.enabled=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = com.gymvip.support.IsolatedPostgresTestConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SchedulePushClaimIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    private final UUID account = UUID.randomUUID();
    private final UUID unknown = UUID.randomUUID();
    private final UUID accepted = UUID.randomUUID();

    @AfterEach
    void cleanOnlyThisTestsFixtures() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            jdbc.update("DELETE FROM notification_outbox WHERE id IN (?,?)", unknown, accepted);
            jdbc.update("DELETE FROM accounts WHERE id=?", account);
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownAndAcceptedScheduleJobsAreNeverClaimedOrReplayed() {
        // The production claim query is global. Reject a busy test schema instead of processing other fixtures.
        assertEquals(0L, jdbc.queryForObject("""
                SELECT COUNT(*) FROM notification_outbox
                WHERE channel='PUSH_SCHEDULE' AND status IN ('PENDING','PROCESSING')
                """, Long.class), "Use an idle isolated test schema; unrelated jobs must not be processed.");

        // Commit before process(): the worker suspends the caller transaction and claims in REQUIRES_NEW.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO accounts(id,email,password_hash,status) VALUES (?,?,?,'ACTIVO')",
                    account, "schedule-claim-" + account + "@example.test", "unused-test-only");
            insertTerminalJob(unknown, "UNKNOWN", "SCHEDULE_LOCAL_RESULT_UNKNOWN", null);
            insertTerminalJob(accepted, "ACCEPTED", null, "projects/fixture/messages/accepted");
        });
        var beforeUnknown = state(unknown);
        var beforeAccepted = state(accepted);
        var messaging = mock(FirebaseMessaging.class);
        var notices = mock(ScheduleNoticeDetailService.class);
        ObjectProvider<FirebaseMessaging> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(messaging);
        var worker = new SchedulePushOutboxWorker(jdbc, provider, notices, true, transactions);

        worker.process();
        worker.process();

        assertEquals(beforeUnknown, state(unknown));
        assertEquals(beforeAccepted, state(accepted));
        verifyNoInteractions(notices, messaging);
        assertEquals(2L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_outbox WHERE owner_account_id=?", Long.class, account));
    }

    private void insertTerminalJob(UUID id, String status, String reason, String providerId) {
        jdbc.update("""
                INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,status,
                    inbox_item_id,owner_account_id,error_message,provider_message_id,retry_count,
                    created_at_utc,processed_at_utc,push_claim_id,push_claimed_at_utc,next_attempt_at)
                VALUES (?,?,'PUSH_SCHEDULE',?,'GYM VIP','Synthetic schedule fixture',?,?,?,?,?,2,
                    CURRENT_TIMESTAMP-INTERVAL '25 hours',CURRENT_TIMESTAMP,?,
                    CURRENT_TIMESTAMP-INTERVAL '11 minutes',CURRENT_TIMESTAMP-INTERVAL '1 minute')
                """, id, "schedule_claim_fixture_" + id, account.toString(), status,
                "schedule:" + UUID.randomUUID(), account, reason, providerId, UUID.randomUUID());
    }

    private Map<String, Object> state(UUID id) {
        return jdbc.queryForMap("""
                SELECT status,retry_count,error_message,provider_message_id,processed_at_utc,
                    push_claim_id,push_claimed_at_utc,next_attempt_at
                FROM notification_outbox WHERE id=?
                """, id);
    }

}
