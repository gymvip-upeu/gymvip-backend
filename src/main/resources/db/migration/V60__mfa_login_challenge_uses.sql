-- Durable replay protection, independent of session lifetime and application replica.
-- No token, TOTP, recovery code or password is retained. No cascading deletion:
-- consuming a challenge remains recorded even after logout/account removal.
CREATE TABLE mfa_login_challenge_uses (
    challenge_id UUID PRIMARY KEY,
    account_id UUID NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT mfa_challenge_consumed_before_expiry CHECK (consumed_at < expires_at)
);

CREATE INDEX idx_mfa_challenge_uses_account ON mfa_login_challenge_uses(account_id);
