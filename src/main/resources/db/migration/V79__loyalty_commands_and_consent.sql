ALTER TABLE loyalty_balances ADD COLUMN revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0);
-- Preserve anomalies for explicit review instead of rewriting historical balances.
ALTER TABLE loyalty_balances ADD CONSTRAINT loyalty_points_nonnegative CHECK(points_balance>=0 AND lifetime_points>=points_balance) NOT VALID;
CREATE INDEX idx_loyalty_client_history ON loyalty_transactions(client_id,created_at_utc,id);
CREATE TABLE loyalty_enrollment_events (
    id UUID PRIMARY KEY,
    client_id UUID NOT NULL REFERENCES clients(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    enrolled BOOLEAN NOT NULL,
    source VARCHAR(20) NOT NULL CHECK(source IN ('SELF','STAFF_DECLARED')),
    policy_version VARCHAR(30) NOT NULL CHECK(policy_version='LOYALTY_V1'),
    evidence_hash VARCHAR(64),
    reason VARCHAR(200) NOT NULL,
    revision INTEGER NOT NULL CHECK(revision>0),
    recorded_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(client_id,revision)
);
CREATE TABLE loyalty_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    client_id UUID NOT NULL REFERENCES clients(id),
    payload_hash VARCHAR(64) NOT NULL,
    result_revision INTEGER CHECK(result_revision>0),
    transaction_id UUID UNIQUE REFERENCES loyalty_transactions(id),
    PRIMARY KEY(actor_account_id,request_id)
);
