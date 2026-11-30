-- Preserve every consent/payment attempt. Only an open attempt reserves the account.
ALTER TABLE directory_membership_intents ADD COLUMN closed_at TIMESTAMPTZ;
ALTER TABLE directory_membership_intents ADD COLUMN closure_reason VARCHAR(20);
UPDATE directory_membership_intents
SET closed_at=activated_at,closure_reason='ACTIVATED' WHERE activated_at IS NOT NULL;
ALTER TABLE directory_membership_intents ADD CONSTRAINT directory_intent_closure_consistency CHECK (
    (closed_at IS NULL AND closure_reason IS NULL) OR
    (closed_at IS NOT NULL AND closure_reason IS NOT NULL AND closure_reason IN ('ACTIVATED','EXPIRED','CANCELLED','FAILED'))
);
DROP INDEX directory_membership_account_unique;
CREATE UNIQUE INDEX directory_membership_open_account_unique
    ON directory_membership_intents(account_id) WHERE closed_at IS NULL;
