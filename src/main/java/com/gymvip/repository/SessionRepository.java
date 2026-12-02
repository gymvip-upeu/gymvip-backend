package com.gymvip.repository;

import com.gymvip.entity.Session;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;
import java.time.Instant;

@Repository
public interface SessionRepository extends JpaRepository<Session, String> {

    /** Consumed challenges survive session revocation; callers participate in the session transaction. */
    @Modifying
    @Query(value = """
            WITH consumption AS (SELECT clock_timestamp() AS consumed_at)
            INSERT INTO mfa_login_challenge_uses (challenge_id, account_id, expires_at, consumed_at)
            SELECT :challengeId, :accountId, :expiresAt, consumed_at FROM consumption
            WHERE CAST(:expiresAt AS TIMESTAMPTZ) > consumed_at
            ON CONFLICT (challenge_id) DO NOTHING
            """, nativeQuery = true)
    int consumeMfaChallenge(@Param("challengeId") UUID challengeId, @Param("accountId") UUID accountId,
                            @Param("expiresAt") Instant expiresAt);

    @Modifying
    @Query("DELETE FROM Session s WHERE s.accountId = :accountId")
    void deleteByAccountId(@Param("accountId") UUID accountId);

    @Modifying
    @Query("DELETE FROM Session s WHERE s.accountId = :accountId AND s.token != :currentToken")
    void deleteByAccountIdAndTokenNot(@Param("accountId") UUID accountId, @Param("currentToken") String currentToken);

    @Modifying
    @Query(value = "UPDATE member_device_tokens SET is_active = false, updated_at_utc = CURRENT_TIMESTAMP WHERE client_id IN (SELECT id FROM clients WHERE account_id = :accountId)", nativeQuery = true)
    void deactivateMemberDevices(@Param("accountId") UUID accountId);
}
