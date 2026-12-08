package com.gymvip.service;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.Message;
import com.gymvip.scheduler.SchedulePushOutboxWorker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Provider is mocked: these tests never claim delivery or contact Firebase. */
class SchedulePushWorkerTest {
    private record Job(UUID id, String item) {}
    private record Update(String sql, List<Object> arguments) {}

    @Test void failureOfFirstClaimDoesNotPreventAnotherClaimFromBeingSent() throws Exception {
        var h = new Harness(2);
        when(h.notices.pushEligibility("member@example.test", h.jobs.getFirst().item()))
                .thenThrow(new IllegalStateException("local database failure"));

        assertDoesNotThrow(h.worker::process);

        assertTrue(h.finished(h.jobs.getFirst(), "UNKNOWN", "SCHEDULE_LOCAL_RESULT_UNKNOWN"));
        assertTrue(h.finished(h.jobs.getLast(), "ACCEPTED", null));
        verify(h.messaging, times(1)).send(any(Message.class));
        h.worker.process();
        verify(h.messaging, times(1)).send(any(Message.class));
    }

    @Test void persistenceFailureAfterSendIsUncertainAndDoesNotResendOrStopTheBatch() throws Exception {
        var h = new Harness(2);
        h.failAcceptedFor = h.jobs.getFirst().id();

        assertDoesNotThrow(h.worker::process);

        assertTrue(h.finished(h.jobs.getFirst(), "UNKNOWN", "SCHEDULE_LOCAL_RESULT_UNKNOWN"));
        assertTrue(h.finished(h.jobs.getLast(), "ACCEPTED", null));
        assertTrue(h.updates.stream().filter(u -> u.arguments().contains("UNKNOWN"))
                .allMatch(u -> u.sql().contains("provider_message_id=COALESCE(?,provider_message_id)")));
        assertFalse(h.updates.stream().anyMatch(u -> u.arguments().contains("PENDING")));
        h.worker.process();
        verify(h.messaging, times(2)).send(any(Message.class));
    }

    @Test void inabilityToPersistLocalUnknownStillAllowsTheRemainingClaim() throws Exception {
        var h = new Harness(2);
        h.failUnknownFor = h.jobs.getFirst().id();
        when(h.notices.pushEligibility("member@example.test", h.jobs.getFirst().item()))
                .thenThrow(new IllegalStateException("local failure"));

        assertDoesNotThrow(h.worker::process);

        assertTrue(h.finished(h.jobs.getLast(), "ACCEPTED", null));
        verify(h.messaging, times(1)).send(any(Message.class));
    }

    @Test void revokedNoticeDoesNotContactTheProvider() throws Exception {
        var h = new Harness(1);
        var job = h.jobs.getFirst();
        when(h.notices.pushEligibility("member@example.test", job.item()))
                .thenReturn(new ScheduleNoticeDetailService.PushEligibility(job.item(), h.account, false));

        h.worker.process();

        assertTrue(h.finished(job, "SKIPPED", "SCHEDULE_NOTICE_REVOKED"));
        verifyNoInteractions(h.messaging);
    }

    @Test void ambiguousProviderResultIsNeverRecordedAsAcceptedOrAutomaticallyRetried() throws Exception {
        var h = new Harness(1);
        when(h.messaging.send(any(Message.class))).thenReturn("");

        h.worker.process();
        h.worker.process();

        assertTrue(h.finished(h.jobs.getFirst(), "UNKNOWN", "UNKNOWN_PROVIDER_RESULT"));
        assertFalse(h.updates.stream().anyMatch(u -> u.arguments().contains("ACCEPTED") || u.arguments().contains("PENDING")));
        verify(h.messaging, times(1)).send(any(Message.class));
    }

    @Test void fatalErrorIsNotSwallowedByPerClaimRecovery() throws Exception {
        var h = new Harness(1);
        when(h.notices.pushEligibility(anyString(), anyString())).thenThrow(new AssertionError("fatal"));
        assertThrows(AssertionError.class, h.worker::process);
        verifyNoInteractions(h.messaging);
    }

    @Test void previouslyUnknownOrAcceptedJobsAreNotClaimed() throws Exception {
        var h = new Harness(2);
        h.states.put(h.jobs.getFirst().id(), "UNKNOWN");
        h.states.put(h.jobs.getLast().id(), "ACCEPTED");
        h.worker.process();
        verifyNoInteractions(h.messaging, h.notices);
        assertEquals("UNKNOWN", h.states.get(h.jobs.getFirst().id()));
        assertEquals("ACCEPTED", h.states.get(h.jobs.getLast().id()));
    }

    private static class Harness {
        final UUID account = UUID.randomUUID(), client = UUID.randomUUID(), binding = UUID.randomUUID();
        final List<Job> jobs = new ArrayList<>();
        final List<Update> updates = new ArrayList<>();
        final Map<UUID, String> states = new HashMap<>();
        final FirebaseMessaging messaging = mock(FirebaseMessaging.class);
        final ScheduleNoticeDetailService notices = mock(ScheduleNoticeDetailService.class);
        final JdbcTemplate jdbc;
        final SchedulePushOutboxWorker worker;
        UUID failAcceptedFor, failUnknownFor;

        @SuppressWarnings("unchecked") Harness(int count) throws Exception {
            for (int i = 0; i < count; i++) jobs.add(new Job(UUID.randomUUID(), UUID.randomUUID().toString()));
            jobs.forEach(job -> states.put(job.id(), "PENDING"));
            jdbc = mock(JdbcTemplate.class, call -> {
                if (!call.getMethod().getName().equals("update")) return RETURNS_DEFAULTS.answer(call);
                String sql = call.getArgument(0);
                var values = new ArrayList<Object>();
                for (int i = 1; i < call.getArguments().length; i++) values.add(call.getArgument(i));
                updates.add(new Update(sql, values));
                if (sql.contains("provider_message_id=COALESCE")) {
                    if ("ACCEPTED".equals(values.getFirst()) && values.contains(failAcceptedFor) && failAcceptedFor != null)
                        throw new IllegalStateException("acceptance persistence failed");
                    if ("UNKNOWN".equals(values.getFirst()) && values.contains(failUnknownFor) && failUnknownFor != null)
                        throw new IllegalStateException("unknown persistence failed");
                    states.put((UUID)values.get(3), (String)values.getFirst());
                }
                if (sql.contains("SET status='PROCESSING'")) states.put((UUID)values.get(1), "PROCESSING");
                return 1;
            });
            when(jdbc.query(contains("FROM notification_outbox"), any(RowMapper.class))).thenAnswer(call -> {
                String sql = call.getArgument(0);
                // Contract check + in-memory states, not an execution of SQL/Flyway.
                assertTrue(sql.matches("(?s).*WHERE\\s+channel='PUSH_SCHEDULE'\\s+AND\\s+status='PENDING'\\s+AND.*"),
                        "Only PENDING jobs may be claimed");
                assertFalse(sql.contains("'UNKNOWN'") || sql.contains("'ACCEPTED'"));
                RowMapper<?> mapper = call.getArgument(1);
                var results = new ArrayList<Object>();
                for (var job : jobs) {
                    if (!"PENDING".equals(states.get(job.id()))) continue;
                    var row = mock(ResultSet.class);
                    when(row.getObject(1, UUID.class)).thenReturn(job.id());
                    when(row.getString(2)).thenReturn("test-" + job.id());
                    when(row.getString(3)).thenReturn("member:" + binding);
                    when(row.getString(4)).thenReturn(job.item());
                    when(row.getObject(5, UUID.class)).thenReturn(account);
                    when(row.getObject(6, UUID.class)).thenReturn(client);
                    when(row.getString(7)).thenReturn("fixture-session");
                    results.add(mapper.mapRow(row, results.size()));
                }
                return results;
            });
            when(jdbc.query(contains("FROM member_device_tokens"), any(RowMapper.class), any(Object[].class))).thenAnswer(call -> {
                var row = mock(ResultSet.class);
                when(row.getObject(1, UUID.class)).thenReturn(binding);
                when(row.getString(2)).thenReturn("fixture-fcm-token");
                when(row.getString(3)).thenReturn("fixture-session");
                return List.of(((RowMapper<?>)call.getArgument(1)).mapRow(row, 0));
            });
            when(jdbc.queryForList(contains("SELECT email"), eq(String.class), eq(account))).thenReturn(List.of("member@example.test"));
            when(notices.pushEligibility(anyString(), anyString())).thenAnswer(call ->
                    new ScheduleNoticeDetailService.PushEligibility(call.getArgument(1), account, true));
            when(messaging.send(any(Message.class))).thenReturn("projects/fixture/messages/accepted");
            ObjectProvider<FirebaseMessaging> provider = mock(ObjectProvider.class);
            when(provider.getIfAvailable()).thenReturn(messaging);
            worker = new SchedulePushOutboxWorker(jdbc, provider, notices, true, new PushOutboxWorkerTest.LocalTransactions());
        }

        boolean finished(Job job, String status, String reason) {
            return updates.stream().anyMatch(u -> u.sql().contains("provider_message_id=COALESCE") &&
                    u.arguments().size() >= 4 && status.equals(u.arguments().getFirst()) &&
                    Objects.equals(reason, u.arguments().get(1)) && u.arguments().contains(job.id()));
        }
    }
}
