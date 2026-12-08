-- Reuse V29/V50/V57 bindings and claims; no historical notice/device is copied.
ALTER TABLE notification_outbox ADD CONSTRAINT ck_schedule_push_owner CHECK(channel<>'PUSH_SCHEDULE' OR (
    owner_account_id IS NOT NULL AND owner_request_subscription_id IS NULL AND inbox_item_id IS NOT NULL
    AND ((binding_session_token IS NULL AND recipient=owner_account_id::text)
        OR (binding_session_token IS NOT NULL AND (
            (owner_client_id IS NOT NULL AND recipient ~ '^member:[0-9a-f-]{36}$')
            OR (owner_client_id IS NULL AND recipient ~ '^account:[0-9a-f-]{36}$'))))
));
CREATE INDEX idx_schedule_push_claims ON notification_outbox(status,next_attempt_at,created_at_utc)
    WHERE channel='PUSH_SCHEDULE';
