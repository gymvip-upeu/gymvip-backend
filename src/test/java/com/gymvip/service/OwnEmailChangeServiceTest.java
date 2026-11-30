package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.features.auth.application.OwnEmailChangeService;
import com.gymvip.features.communications.application.CommsServiceClient;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import java.util.*;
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
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->service.start(actor.getEmail(),"new@example.test","bad"));
        verifyNoInteractions(jdbc,comms,transactions);
    }
    @SuppressWarnings("unchecked")
    @Test void incorrectCodePersistsAttemptWithoutReplacingEmailOrRevokingSession() {
        var jdbc=mock(JdbcTemplate.class);var accounts=mock(AccountRepository.class);var passwords=mock(PasswordEncoder.class);
        var sessions=mock(SessionRepository.class);var comms=mock(CommsServiceClient.class);var tx=mock(TransactionTemplate.class);
        var actor=account();var challenge=UUID.randomUUID();when(accounts.findByEmailIgnoreCase(actor.getEmail())).thenReturn(Optional.of(actor));
        when(tx.execute(any())).thenAnswer(invocation->((TransactionCallback<Object>)invocation.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        when(jdbc.queryForList(contains("SELECT old_email,new_email"),eq(challenge),eq(actor.getId())))
            .thenReturn(List.of(Map.of("old_email",actor.getEmail(),"new_email","new@example.test","code_hash","hash")));
        var service=new OwnEmailChangeService(jdbc,accounts,sessions,passwords,comms,mock(AuditService.class),tx);
        assertThrows(IllegalArgumentException.class,()->service.confirm(actor.getEmail(),challenge,"123456"));
        verify(jdbc).update(contains("attempts=attempts+1"),eq(challenge));
        verifyNoInteractions(sessions,comms);
        verify(jdbc,never()).update(startsWith("UPDATE accounts"),any(),any(),any());
    }
    private Account account() { var account=new Account();account.setId(UUID.randomUUID());account.setEmail("old@example.test");account.setPasswordHash("hash");account.setStatus("ACTIVO");return account; }
}
