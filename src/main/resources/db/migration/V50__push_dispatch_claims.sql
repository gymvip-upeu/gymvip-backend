-- A committed claim owns remote delivery without holding a database transaction open.
ALTER TABLE notification_outbox ADD COLUMN push_claim_id UUID;
ALTER TABLE notification_outbox ADD COLUMN push_claimed_at_utc TIMESTAMPTZ;
CREATE INDEX idx_push_processing_claims ON notification_outbox(push_claimed_at_utc)
    WHERE channel='PUSH' AND status='PROCESSING';
