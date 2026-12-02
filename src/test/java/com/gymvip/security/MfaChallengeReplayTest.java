package com.gymvip.security;

import com.gymvip.entity.Account;
import com.gymvip.exception.InvalidCredentialsException;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.service.AuthServiceImpl;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MfaChallengeReplayTest {
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final SessionRepository sessions = mock(SessionRepository.class);
    private final JwtService jwt = new JwtService();
    private final TotpService totp = new TotpService();
    private final AuthServiceImpl service = new AuthServiceImpl(accounts, sessions,
            mock(PasswordEncoder.class), new LoginAttemptService(), jwt);
    private Account actor;

    @BeforeEach void setup() {
        actor = new Account(UUID.randomUUID(), "mfa@example.test", "unused", Set.of("SUPER_ADMIN"), "ACTIVO", false);
        actor.setMfaEnabled(true);
        actor.setTotpSecret(totp.generateSecret());
        when(accounts.findByIdForMfaVerification(actor.getId())).thenReturn(Optional.of(actor));
        // The integration test exercises the actual PostgreSQL unique-key consumption.
        when(sessions.consumeMfaChallenge(any(), eq(actor.getId()), any())).thenReturn(1, 0);
        ReflectionTestUtils.setField(service, "totpService", totp);
    }

    @Test void consumedChallengeCannotCreateAnotherSessionEvenAfterLogout() {
        String challenge = jwt.generateMfaChallengeToken(actor);
        var response = service.verifyMfaLogin(challenge, validCode(), "127.0.0.1", "qa");
        assertNotNull(response.token());
        service.logout(response.token());
        assertThrows(InvalidCredentialsException.class,
                () -> service.verifyMfaLogin(challenge, validCode(), "127.0.0.1", "qa"));
        verify(sessions, times(1)).save(any());
    }

    @Test void incorrectOtpDoesNotBurnChallenge() {
        String challenge = jwt.generateMfaChallengeToken(actor);
        assertThrows(InvalidCredentialsException.class,
                () -> service.verifyMfaLogin(challenge, "invalid", "127.0.0.1", "qa"));
        verify(sessions, never()).save(any());
        verify(sessions, never()).consumeMfaChallenge(any(), any(), any());
        assertNotNull(service.verifyMfaLogin(challenge, validCode(), "127.0.0.1", "qa").token());
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = "not-a-uuid")
    void signedChallengeWithoutValidUniqueIdIsRejected(String id) {
        assertTrue(jwt.validateMfaChallengeToken(signedChallenge(id, "MFA_CHALLENGE", Instant.now().plusSeconds(60))).isEmpty());
    }

    @Test void wrongPurposeAndExpiredChallengeAreRejected() {
        assertTrue(jwt.validateMfaChallengeToken(signedChallenge(UUID.randomUUID().toString(), "SESSION", Instant.now().plusSeconds(60))).isEmpty());
        assertTrue(jwt.validateMfaChallengeToken(signedChallenge(UUID.randomUUID().toString(), "MFA_CHALLENGE", Instant.now().minusSeconds(60))).isEmpty());
    }

    private String validCode() {
        return totp.generateCodeForStep(actor.getTotpSecret(), Instant.now().getEpochSecond() / 30);
    }

    private String signedChallenge(String id, String purpose, Instant expiration) {
        SecretKey key = (SecretKey) ReflectionTestUtils.getField(jwt, "signingKey");
        return Jwts.builder().id(id).subject(actor.getEmail()).claim("accountId", actor.getId().toString())
                .claim("purpose", purpose).issuedAt(new Date()).expiration(Date.from(expiration))
                .signWith(key, Jwts.SIG.HS256).compact();
    }
}
