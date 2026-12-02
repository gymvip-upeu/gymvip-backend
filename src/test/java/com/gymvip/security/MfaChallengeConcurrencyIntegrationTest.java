package com.gymvip.security;

import com.gymvip.dto.LoginRequest;
import com.gymvip.entity.Account;
import com.gymvip.exception.InvalidCredentialsException;
import com.gymvip.repository.AccountRepository;
import com.gymvip.service.AuthService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Requires the CI PostgreSQL service; never substitutes in-memory uniqueness for database evidence. */
@SpringBootTest
class MfaChallengeConcurrencyIntegrationTest {
    @Autowired AuthService auth;
    @Autowired AccountRepository accounts;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired TotpService totp;
    @Autowired PlatformTransactionManager transactions;
    private static final String PASSWORD = "FixtureOnlyPassword!";
    private static final String RECOVERY = "1234-5678";
    private Account account;

    @BeforeEach void createFixture() {
        UUID id = UUID.randomUUID();
        account = new Account(id, "mfa-replay-" + id + "@example.test", passwords.encode(PASSWORD),
                Set.of("SUPER_ADMIN"), "ACTIVO", true);
        account.setTotpSecret(totp.generateSecret());
        account.setMfaRecoveryHashes(totp.hashRecoveryCode(RECOVERY));
        accounts.saveAndFlush(account);
    }

    @AfterEach void removeOnlyOwnFixture() {
        if (account == null) return;
        jdbc.update("DELETE FROM sessions WHERE account_id=?", account.getId());
        jdbc.update("DELETE FROM mfa_login_challenge_uses WHERE account_id=?", account.getId());
        jdbc.update("DELETE FROM accounts WHERE id=?", account.getId());
    }

    @Test void sameChallengeAcrossConcurrentTransactionsCreatesExactlyOneSession() throws Exception {
        String challenge = challenge();
        List<Boolean> outcomes = race(challenge, challenge, validOtp());
        assertEquals(1, outcomes.stream().filter(Boolean::booleanValue).count());
        assertEquals(1, count("sessions"));
        assertEquals(1, count("mfa_login_challenge_uses"));
    }

    @Test void differentChallengesCannotConsumeSameRecoveryCodeTwice() throws Exception {
        String first = challenge();
        String second = challenge();
        assertFalse(first.equals(second));
        List<Boolean> outcomes = race(first, second, RECOVERY);
        assertEquals(1, outcomes.stream().filter(Boolean::booleanValue).count());
        assertEquals(1, count("sessions"));
        assertEquals(1, count("mfa_login_challenge_uses"));
        assertEquals("", jdbc.queryForObject("SELECT mfa_recovery_hashes FROM accounts WHERE id=?", String.class, account.getId()));
    }

    @Test void wrongOtpDoesNotConsumeAndLogoutCannotRestoreUsedChallenge() {
        String challenge = challenge();
        assertThrows(InvalidCredentialsException.class,
                () -> auth.verifyMfaLogin(challenge, "invalid", "127.0.0.1", "ci"));
        assertEquals(0, count("mfa_login_challenge_uses"));
        assertEquals(0, count("sessions"));
        var response = auth.verifyMfaLogin(challenge, validOtp(), "127.0.0.1", "ci");
        auth.logout(response.token());
        assertEquals(0, count("sessions"));
        assertEquals(1, count("mfa_login_challenge_uses"));
        assertThrows(InvalidCredentialsException.class,
                () -> auth.verifyMfaLogin(challenge, validOtp(), "127.0.0.1", "ci"));
        assertEquals(0, count("sessions"));
    }

    @Test void rollbackRestoresRecoveryCodeAndChallengeWhenSessionDoesNotCommit() {
        String challenge = challenge();
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            auth.verifyMfaLogin(challenge, RECOVERY, "127.0.0.1", "ci");
            status.setRollbackOnly();
        });
        assertEquals(0, count("sessions"));
        assertEquals(0, count("mfa_login_challenge_uses"));
        assertEquals(totp.hashRecoveryCode(RECOVERY),
                jdbc.queryForObject("SELECT mfa_recovery_hashes FROM accounts WHERE id=?", String.class, account.getId()));
        assertNotNull(auth.verifyMfaLogin(challenge, RECOVERY, "127.0.0.1", "ci").token());
        assertEquals(1, count("sessions"));
        assertEquals(1, count("mfa_login_challenge_uses"));
    }

    private String challenge() {
        var response = auth.login(new LoginRequest(account.getEmail(), PASSWORD), "127.0.0.1", "ci");
        assertTrue(response.mfaRequired());
        assertNull(response.token());
        return response.challengeToken();
    }

    private String validOtp() {
        return totp.generateCodeForStep(account.getTotpSecret(), Instant.now().getEpochSecond() / 30);
    }

    private int count(String table) {
        // Only the two literal fixture tables above are allowed; no external identifiers.
        if (!Set.of("sessions", "mfa_login_challenge_uses").contains(table)) throw new IllegalArgumentException();
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE account_id=?", Integer.class, account.getId());
    }

    private List<Boolean> race(String first, String second, String code) throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try {
            var futures = List.of(first, second).stream().map(challenge -> pool.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start barrier expired");
                try {
                    auth.verifyMfaLogin(challenge, code, "127.0.0.1", "ci");
                    return true;
                } catch (InvalidCredentialsException expected) {
                    return false;
                }
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            return List.of(futures.get(0).get(30, TimeUnit.SECONDS), futures.get(1).get(30, TimeUnit.SECONDS));
        } finally {
            start.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}
