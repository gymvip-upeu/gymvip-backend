package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.service.OwnEmailChangeService;
import com.gymvip.integration.CommsServiceClient;
import com.gymvip.service.AuditService;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class OwnEmailChangeServiceTest {
    @Test void normalizesEmailAndRejectsInjection() {
        assertEquals("ana@example.test",OwnEmailChangeService.normalize(" Ana@Example.test "));
        assertThrows(IllegalArgumentException.class,()->OwnEmailChangeService.normalize("ana@example.test\r\nBcc: bad@test.pe"));
    }
    @Test void rejectsWrongPasswordBeforeStoringOrSendingAnything() {
        var jdbc=mock(JdbcTemplate.class);var accounts=mock(AccountRepository.class);var passwords=mock(PasswordEncoder.class);
        var comms=mock(CommsServiceClient.class);var transactions=mock(TransactionTemplate.class);
        var actor=account();when(accounts.findByEmailIgnoreCase(actor.getEmail())).thenReturn(Optional.of(actor));
        var service=new OwnEmailChangeService(jdbc,accounts,mock(SessionRepository.class),passwords,comms,mock(AuditService.class),transactions);
        var error=assertThrows(OwnEmailChangeService.Failure.class,()->service.start(actor.getEmail(),"new@example.test","bad"));
        assertEquals(OwnEmailChangeService.Problem.INVALID_PASSWORD,error.problem());
        verifyNoInteractions(jdbc,comms,transactions);
    }
    @SuppressWarnings("unchecked")
    @Test void activeDuplicateReturnsSameChallengeWithoutResending() {
        var jdbc=mock(JdbcTemplate.class);var accounts=mock(AccountRepository.class);var passwords=mock(PasswordEncoder.class);
        var comms=mock(CommsServiceClient.class);var tx=mock(TransactionTemplate.class);
        var actor=account();var challenge=UUID.randomUUID();
        when(accounts.findByEmailIgnoreCase(actor.getEmail())).thenReturn(Optional.of(actor));
        stubAccountLock(jdbc,actor);
        when(passwords.matches("fixture",actor.getPasswordHash())).thenReturn(true);
        when(tx.execute(any())).thenAnswer(invocation->((TransactionCallback<Object>)invocation.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        when(jdbc.queryForList(contains("SELECT id,new_email,dispatched"),eq(actor.getId())))
            .thenReturn(List.of(Map.of("id",challenge,"new_email","new@example.test","dispatched",true,"remaining_seconds",421)));
        when(jdbc.queryForObject(contains("SELECT COUNT(*)"),eq(Integer.class),eq(actor.getId()))).thenReturn(0);
        when(comms.sendAccountSecurityEmail(anyString(),anyString(),anyString(),anyMap()))
            .thenReturn(new CommsServiceClient.CommsDispatchResult(true,"fixture","ACEPTADO_PROVEEDOR",null));
        var service=new OwnEmailChangeService(jdbc,accounts,mock(SessionRepository.class),passwords,comms,mock(AuditService.class),tx);
        assertEquals(new OwnEmailChangeService.Challenge(challenge,8),service.start(actor.getEmail(),"new@example.test","fixture"));
        verifyNoInteractions(comms);
    }
    @SuppressWarnings("unchecked")
    @Test void ambiguousDispatchKeepsReservationAndDoesNotIssueAnotherCode() {
        var jdbc=mock(JdbcTemplate.class);var accounts=mock(AccountRepository.class);var passwords=mock(PasswordEncoder.class);
        var comms=mock(CommsServiceClient.class);var tx=mock(TransactionTemplate.class);
        var actor=account();var savedChallenge=new AtomicReference<UUID>();
        when(accounts.findByEmailIgnoreCase(actor.getEmail())).thenReturn(Optional.of(actor));
        stubAccountLock(jdbc,actor);
        when(passwords.matches("fixture",actor.getPasswordHash())).thenReturn(true);
        when(passwords.encode(any())).thenReturn("fixture-hash");
        when(tx.execute(any())).thenAnswer(invocation->((TransactionCallback<Object>)invocation.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        when(jdbc.queryForList(contains("SELECT id,new_email,dispatched"),eq(actor.getId())))
            .thenAnswer(call -> savedChallenge.get()==null ? List.of() :
                List.of(Map.of("id",savedChallenge.get(),"new_email","new@example.test","dispatched",false,
                    "dispatch_outcome_unknown",true,"remaining_seconds",410)));
        when(jdbc.queryForList(contains("SET dispatch_outcome_unknown=TRUE"),any(UUID.class)))
            .thenAnswer(call -> {
                savedChallenge.set(call.getArgument(1));
                return List.of(Map.of("remaining_seconds",580));
            });
        when(comms.sendAccountSecurityEmail(anyString(),anyString(),anyString(),anyMap()))
            .thenReturn(new CommsServiceClient.CommsDispatchResult(false,null,"DESCONOCIDO","Provider failure"));
        var service=new OwnEmailChangeService(jdbc,accounts,mock(SessionRepository.class),passwords,comms,mock(AuditService.class),tx);
        var uncertain=assertThrows(OwnEmailChangeService.Failure.class,()->service.start(actor.getEmail(),"new@example.test","fixture"));
        assertEquals(OwnEmailChangeService.Problem.DELIVERY_UNKNOWN,uncertain.problem());
        assertEquals(new OwnEmailChangeService.Challenge(savedChallenge.get(),10),uncertain.pendingChallenge());
        assertEquals(580,uncertain.retryAfterSeconds());
        var duplicate=assertThrows(OwnEmailChangeService.Failure.class,()->service.start(actor.getEmail(),"new@example.test","fixture"));
        assertEquals(OwnEmailChangeService.Problem.DELIVERY_UNKNOWN,duplicate.problem());
        assertEquals(new OwnEmailChangeService.Challenge(uncertain.pendingChallenge().challengeId(),7),duplicate.pendingChallenge());
        assertEquals(410,duplicate.retryAfterSeconds());
        verify(jdbc,never()).update(contains("SET code_hash=NULL"),any(UUID.class));
        verify(comms,times(1)).sendAccountSecurityEmail(anyString(),anyString(),anyString(),anyMap());
    }
    @SuppressWarnings("unchecked")
    @Test void incorrectCodePersistsAttemptWithoutReplacingEmailOrRevokingSession() {
        var jdbc=mock(JdbcTemplate.class);var accounts=mock(AccountRepository.class);var passwords=mock(PasswordEncoder.class);
        var sessions=mock(SessionRepository.class);var comms=mock(CommsServiceClient.class);var tx=mock(TransactionTemplate.class);
        var actor=account();var challenge=UUID.randomUUID();when(accounts.findByEmailIgnoreCase(actor.getEmail())).thenReturn(Optional.of(actor));
        stubAccountLock(jdbc,actor);
        when(tx.execute(any())).thenAnswer(invocation->((TransactionCallback<Object>)invocation.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        when(jdbc.queryForList(contains("SELECT old_email,new_email"),eq(challenge),eq(actor.getId())))
            .thenReturn(List.of(Map.of("old_email",actor.getEmail(),"new_email","new@example.test","code_hash","hash")));
        var service=new OwnEmailChangeService(jdbc,accounts,sessions,passwords,comms,mock(AuditService.class),tx);
        assertThrows(IllegalArgumentException.class,()->service.confirm(actor.getEmail(),challenge,"123456"));
        verify(jdbc).update(contains("attempts=attempts+1"),eq(challenge));
        verifyNoInteractions(sessions,comms);
        verify(jdbc,never()).update(startsWith("UPDATE accounts"),any(),any(),any());
    }
    private void stubAccountLock(JdbcTemplate jdbc, Account actor) {
        when(jdbc.queryForList(contains("SELECT id FROM accounts"),eq(actor.getId()),eq(actor.getEmail()),eq(actor.getPasswordHash())))
            .thenReturn(List.of(Map.of("id",actor.getId())));
    }
    private Account account() { var account=new Account();account.setId(UUID.randomUUID());account.setEmail("old@example.test");account.setPasswordHash("hash");account.setStatus("ACTIVO");return account; }
}
